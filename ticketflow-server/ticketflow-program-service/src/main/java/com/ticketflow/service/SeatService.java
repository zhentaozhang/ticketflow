package com.ticketflow.service;

import cn.hutool.core.bean.BeanUtil;
import lombok.RequiredArgsConstructor;
import cn.hutool.core.collection.CollectionUtil;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.TypeReference;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.dto.SeatListDto;
import com.ticketflow.entity.ProgramShowTime;
import com.ticketflow.entity.Seat;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.BusinessStatus;
import com.ticketflow.service.enums.SeatType;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.mapper.SeatMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.util.CacheTtlUtil;
import com.ticketflow.util.StringUtil;
import com.ticketflow.cache.ProgramSeatCacheData;
import com.ticketflow.redisson.servicelock.LockType;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.vo.ProgramVo;
import com.ticketflow.vo.SeatRelateInfoVo;
import com.ticketflow.vo.SeatVo;
import com.ticketflow.vo.TicketCategoryVo;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static com.ticketflow.core.DistributedLockConstants.GET_SEAT_LOCK;

/**
 * 座位管理 Service（CRUD + Redis 缓存管理 + 数据同步）。
 * 核心职责：
 * 1. 座位数据的 DB 存储与缓存写入（add/batchAdd/relateInfo）
 * 2. 按节目 + 票档查询可用座位（getSeatVoByProgramAndTicket）
 * 3. 座位数据的程序化初始化（programCacheDataInit）
 * <p>
 * 数据写入路径：SeatService.add → DB insert → Redis HMSET → 余票初始化
 * 数据查询路径：getSeatVoByProgramAndTicket → Redis hvals → Java 合并（no_sold + lock + sold）
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SeatService {

    private final RedisCache redisCache;
    private final SeatMapper seatMapper;
    private final ProgramShowTimeService programShowTimeService;
    private final ServiceLockTool serviceLockTool;
    private final TicketCategoryService ticketCategoryService;
    private final ProgramSeatCacheData programSeatCacheData;
    /**
     * 按节目+票档查询座位，带两级防并发：
     *   @ServiceLock(Read) — 控制数据预热阶段的并发加载
     *   ReentrantLock(GET_SEAT_LOCK) — 防止同一节目+票档的缓存重建并发（double-check 模式）
     * 查询顺序：Redis 三区 hash（no_sold + lock + sold）→ 缓存未命中则 DB 加载
     * 写入缓存时按 sellStatus 拆分到三个 hash 中，TTL 由调用方控制
     */
    public List<SeatVo> listSeat(Long programId, Long ticketCategoryId, Long expireTime, TimeUnit timeUnit) {
        List<SeatVo> seatVoList = listSeatFromCache(programId, ticketCategoryId);
        if (CollectionUtil.isNotEmpty(seatVoList)) {
            return seatVoList;
        }
        // DB 已确认该票档没有座位：短 TTL 占位，避免不存在的票档被反复回源打库。
        RedisKeyBuild emptyKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_EMPTY_PLACEHOLDER, programId, ticketCategoryId);
        if (Boolean.TRUE.equals(redisCache.hasKey(emptyKey))) {
            return new ArrayList<>();
        }
        RLock lock = serviceLockTool.getLock(LockType.Reentrant, GET_SEAT_LOCK, new String[]{String.valueOf(programId),
                String.valueOf(ticketCategoryId)});
        if (!serviceLockTool.tryLock(lock, "GET_SEAT_LOCK:" + programId + ":" + ticketCategoryId)) {
            // 等超时：可能有另一个请求正在重建这份缓存。先再查一次（说不定刚好填好），
            // 仍然没有就快速失败——这时候改成无锁重建，会把数据库也一起拖进来
            seatVoList = listSeatFromCache(programId, ticketCategoryId);
            if (CollectionUtil.isNotEmpty(seatVoList)) {
                return seatVoList;
            }
            throw new TicketFlowFrameException(BaseCode.CACHE_LOAD_LOCK_TIMEOUT);
        }
        try {
            seatVoList = listSeatFromCache(programId, ticketCategoryId);
            if (CollectionUtil.isNotEmpty(seatVoList)) {
                return seatVoList;
            }
            LambdaQueryWrapper<Seat> seatLambdaQueryWrapper =
                    Wrappers.lambdaQuery(Seat.class).eq(Seat::getProgramId, programId)
                            .eq(Seat::getTicketCategoryId, ticketCategoryId);
            List<Seat> seats = seatMapper.selectList(seatLambdaQueryWrapper);
            if (CollectionUtil.isEmpty(seats)) {
                // 30s：足够挡住同一波重复请求，又不至于让刚导入的座位长时间不可见。
                redisCache.set(emptyKey, "1", 30, TimeUnit.SECONDS);
                return new ArrayList<>();
            }
            for (Seat seat : seats) {
                SeatVo seatVo = new SeatVo();
                BeanUtil.copyProperties(seat, seatVo);
                seatVo.setSeatTypeName(SeatType.getMsg(seat.getSeatType()));
                seatVoList.add(seatVo);
            }
            Map<Integer, List<SeatVo>> seatMap = seatVoList.stream().collect(Collectors.groupingBy(SeatVo::getSellStatus));
            List<SeatVo> noSoldSeatVoList = seatMap.get(SellStatus.NO_SOLD.getCode());
            List<SeatVo> lockSeatVoList = seatMap.get(SellStatus.LOCK.getCode());
            List<SeatVo> soldSeatVoList = seatMap.get(SellStatus.SOLD.getCode());
            if (CollectionUtil.isNotEmpty(noSoldSeatVoList)) {
                redisCache.putHash(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH,
                                programId, ticketCategoryId), noSoldSeatVoList.stream()
                                .collect(Collectors.toMap(s -> String.valueOf(s.getId()), s -> s, (v1, v2) -> v2))
                        , expireTime, timeUnit);

                Map<String, List<SeatVo>> rowSeatMap = noSoldSeatVoList.stream()
                        .sorted(Comparator.comparingInt(SeatVo::getColCode))
                        .collect(Collectors.groupingBy(s -> String.valueOf(s.getRowCode()), LinkedHashMap::new, Collectors.toList()));
                redisCache.set(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_ROW_INDEX,
                                programId, ticketCategoryId), rowSeatMap, expireTime, timeUnit);
            }
            if (CollectionUtil.isNotEmpty(lockSeatVoList)) {
                redisCache.putHash(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH,
                                programId, ticketCategoryId), lockSeatVoList.stream()
                                .collect(Collectors.toMap(s -> String.valueOf(s.getId()), s -> s, (v1, v2) -> v2))
                        , expireTime, timeUnit);
            }
            if (CollectionUtil.isNotEmpty(soldSeatVoList)) {
                redisCache.putHash(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_SOLD_RESOLUTION_HASH,
                                programId, ticketCategoryId)
                        , soldSeatVoList.stream()
                                .collect(Collectors.toMap(s -> String.valueOf(s.getId()), s -> s, (v1, v2) -> v2))
                        , expireTime, timeUnit);
            }
            // 排级座位 id 索引：选座页按可视排拉取时靠它定位座位 id。
            // 与「未售排级索引」不同，这里包含全部状态的座位——已售座位也要画灰格子。
            writeRowSeatIdIndex(programId, ticketCategoryId, seatVoList, expireTime, timeUnit);
            // 版本号先落到 0：Lua 每次座位迁移 INCR，客户端拿到的就是稳定可比的值。
            initSeatVersionIfAbsent(programId, ticketCategoryId, expireTime, timeUnit);
            seatVoList = seatVoList.stream().sorted(Comparator.comparingInt(SeatVo::getRowCode)
                    .thenComparingInt(SeatVo::getColCode)).collect(Collectors.toList());
            return seatVoList;
        } finally {
            if (lock != null && lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 写入排级座位 id 索引（field=排号，value=该排座位 id 的 JSON 数组）。
     * <p>
     * 与 {@code PROGRAM_SEAT_ROW_INDEX}（只含未售、供自动配座使用）不同，这里包含全部状态的座位：
     * 选座页要把已售座位画成灰格子，缺了它们前端会以为「这排只有 3 个座」。
     */
    private void writeRowSeatIdIndex(Long programId, Long ticketCategoryId, List<SeatVo> seats,
                                     Long expireTime, TimeUnit timeUnit) {
        Map<String, List<String>> rowSeatIdMap = seats.stream()
                .filter(seat -> seat.getRowCode() != null && seat.getId() != null)
                .sorted(Comparator.comparingInt(SeatVo::getRowCode).thenComparingInt(SeatVo::getColCode))
                .collect(Collectors.groupingBy(seat -> String.valueOf(seat.getRowCode()),
                        LinkedHashMap::new,
                        Collectors.mapping(seat -> String.valueOf(seat.getId()), Collectors.toList())));
        if (rowSeatIdMap.isEmpty()) {
            return;
        }
        Map<String, String> payload = rowSeatIdMap.entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, entry -> JSON.toJSONString(entry.getValue())));
        redisCache.putHash(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_ROW_SEAT_IDS,
                programId, ticketCategoryId), payload, expireTime, timeUnit);
    }

    /**
     * 座位图版本号不存在时落一个 0。
     * <p>
     * 不初始化的话版本号在第一次座位变更前是 null，客户端每次都得全量拉一遍；
     * 初始化成 0 之后，第一次变更 INCR 到 1，前后版本都可比较。
     */
    private void initSeatVersionIfAbsent(Long programId, Long ticketCategoryId,
                                         Long expireTime, TimeUnit timeUnit) {
        try {
            redisCache.setIfAbsent(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_VERSION,
                    programId, "all"), "0", expireTime, timeUnit);
            redisCache.setIfAbsent(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_VERSION,
                    programId, ticketCategoryId), "0", expireTime, timeUnit);
        } catch (Exception e) {
            log.warn("初始化座位图版本号失败 programId : {} ticketCategoryId : {}",
                    programId, ticketCategoryId, e);
        }
    }

    /**
     * 按排读取座位（选座页可视区域）。
     * <p>
     * 排级 id 索引缺失时回退 {@link #listSeat} 全量读并顺手补建索引：
     * 老数据升级上来时第一次访问仍然是全量，但只慢这一次。
     *
     * @param programId        节目 id
     * @param ticketCategoryId 票档 id
     * @param rowCodes         需要读取的排号
     * @param expireTime       缓存有效期
     * @param timeUnit         有效期单位
     * @return 这些排的座位
     */
    public List<SeatVo> listSeatByRows(Long programId, Long ticketCategoryId, List<Integer> rowCodes,
                                       Long expireTime, TimeUnit timeUnit) {
        if (CollectionUtil.isEmpty(rowCodes)) {
            return listSeat(programId, ticketCategoryId, expireTime, timeUnit);
        }
        List<String> keys = new ArrayList<>(4);
        keys.add(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH,
                programId, ticketCategoryId).getRelKey());
        keys.add(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH,
                programId, ticketCategoryId).getRelKey());
        keys.add(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_SOLD_RESOLUTION_HASH,
                programId, ticketCategoryId).getRelKey());
        keys.add(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_ROW_SEAT_IDS,
                programId, ticketCategoryId).getRelKey());
        List<SeatVo> seatVoList = programSeatCacheData.getDataByRows(keys, rowCodes.toArray(new Integer[0]));
        if (CollectionUtil.isNotEmpty(seatVoList)) {
            applyBitmapState(programId, ticketCategoryId, seatVoList);
            return seatVoList;
        }
        // 索引缺失（老数据/缓存重建中）：回退全量读，顺手把索引建出来，下一次就只读可视排。
        List<SeatVo> allSeats = listSeat(programId, ticketCategoryId, expireTime, timeUnit);
        if (CollectionUtil.isNotEmpty(allSeats)) {
            writeRowSeatIdIndex(programId, ticketCategoryId, allSeats, expireTime, timeUnit);
        }
        Set<Integer> wanted = new HashSet<>(rowCodes);
        return allSeats.stream()
                .filter(seat -> seat.getRowCode() != null && wanted.contains(seat.getRowCode()))
                .collect(Collectors.toList());
    }

    /**
     * 读取座位图版本号（节目级）。
     * <p>
     * 版本号由三个写座位状态的 Lua 脚本在每次座位迁移后自增，
     * 选座页把它当 ETag：版本没变就返回 304，前端继续用本地那份座位图。
     *
     * @param programId 节目 id
     * @return 版本号；key 不存在时返回 null
     */
    public String getSeatVersion(Long programId) {
        return redisCache.get(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_VERSION,
                programId, "all"), String.class);
    }

    /**
     * 从 Redis 三区 Hash（未售/锁定/已售）合并查询座位列表。
     * Lua 脚本按 sellStatus 分别读取后合并返回。
     *
     * @param programId 节目 ID
     * @param ticketCategoryId 票档 ID
     * @return 座位 Vo 列表
     */
    public List<SeatVo> listSeatFromCache(Long programId, Long ticketCategoryId) {
        List<String> keys = new ArrayList<>(4);
        keys.add(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH,
                programId, ticketCategoryId).getRelKey());
        keys.add(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH,
                programId, ticketCategoryId).getRelKey());
        keys.add(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_SOLD_RESOLUTION_HASH,
                programId, ticketCategoryId).getRelKey());
        List<SeatVo> seatVoList = programSeatCacheData.getData(keys, new String[]{});
        applyBitmapState(programId, ticketCategoryId, seatVoList);
        return seatVoList;
    }

    /**
     * 读路径以位图为权威座位状态：用 avail_bm/sold_bm 覆盖返回座位的 sellStatus，
     * Hash 仅作为座位元数据（价格/排号/列号）投影。
     */
    private void applyBitmapState(Long programId, Long ticketCategoryId, List<SeatVo> seatVoList) {
        if (CollectionUtil.isEmpty(seatVoList)) {
            return;
        }
        byte[] avail = redisCache.getBytes(RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_AVAIL_BITMAP, programId, ticketCategoryId));
        if (avail == null || avail.length == 0) {
            return;
        }
        byte[] sold = redisCache.getBytes(RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_SOLD_BITMAP, programId, ticketCategoryId));
        List<String> seatIds = seatVoList.stream().map(seat -> String.valueOf(seat.getId())).toList();
        Map<String, String> denseMap;
        try {
            denseMap = redisCache.multiGetForHashWithNulls(RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_SEAT_DENSE_INDEX, programId, ticketCategoryId), seatIds, String.class);
        } catch (Exception e) {
            log.warn("读取座位密集下标失败 programId : {} categoryId : {}", programId, ticketCategoryId, e);
            return;
        }
        for (SeatVo seat : seatVoList) {
            String denseStr = denseMap.get(String.valueOf(seat.getId()));
            if (denseStr == null) {
                continue;
            }
            int denseIdx;
            try {
                denseIdx = Integer.parseInt(denseStr);
            } catch (NumberFormatException e) {
                continue;
            }
            boolean isAvail = readBit(avail, denseIdx);
            if (isAvail) {
                seat.setSellStatus(SellStatus.NO_SOLD.getCode());
            } else if (sold != null && readBit(sold, denseIdx)) {
                seat.setSellStatus(SellStatus.SOLD.getCode());
            } else {
                seat.setSellStatus(SellStatus.LOCK.getCode());
            }
        }
    }

    private boolean readBit(byte[] bitmap, int bitOffset) {
        int byteIndex = bitOffset >>> 3;
        if (byteIndex >= bitmap.length) {
            return false;
        }
        return (bitmap[byteIndex] & (1 << (7 - (bitOffset & 7)))) != 0;
    }

    /**
     * 获取座位关联信息（演出时间 + 票档 + 票价区间座位 Map）。
     * 仅允许已开启选座的节目查询。
     * <p>
     * 节目本身由调用方（Controller）解析好后传入：座位模块不负责节目缓存的加载与回源，
     * 因此这里不再反向依赖 {@code ProgramService}。
     *
     * @param programVo   已解析的节目详情（非空）
     * @param seatListDto 座位查询参数
     * @return 座位关联信息 Vo
     */
    public SeatRelateInfoVo relateInfo(ProgramVo programVo, SeatListDto seatListDto) {
        SeatRelateInfoVo seatRelateInfoVo = new SeatRelateInfoVo();
        if (BusinessStatus.NO.getCode().equals(programVo.getPermitChooseSeat())) {
            throw new TicketFlowFrameException(BaseCode.PROGRAM_NOT_ALLOW_CHOOSE_SEAT);
        }
        ProgramShowTime programShowTime =
                programShowTimeService.getShowTime(seatListDto.getProgramId());
        List<TicketCategoryVo> ticketCategoryVoList = ticketCategoryService
                .listTicketCategoryByProgramId(programVo.getId(), programShowTime.getShowTime());

        long expireSeconds = CacheTtlUtil.calculateExpireSeconds(programShowTime.getShowTime());
        List<Integer> rowCodes = seatListDto.getRowCodes();
        List<SeatVo> seatVos = new ArrayList<>();
        for (TicketCategoryVo ticketCategoryVo : ticketCategoryVoList) {
            if (CollectionUtil.isEmpty(rowCodes)) {
                seatVos.addAll(listSeat(seatListDto.getProgramId(), ticketCategoryVo.getId(),
                        expireSeconds, TimeUnit.SECONDS));
            } else {
                // 按排读：只取可视区域的座位，避免整场 HVALS（8000 座 × 5 票档 ≈ 5MB/次）。
                seatVos.addAll(listSeatByRows(seatListDto.getProgramId(), ticketCategoryVo.getId(),
                        rowCodes, expireSeconds, TimeUnit.SECONDS));
            }
        }

        Map<String, List<SeatVo>> seatVoMap =
                seatVos.stream().collect(Collectors.groupingBy(seatVo -> seatVo.getPrice().toString()));
        seatRelateInfoVo.setProgramId(programVo.getId());
        seatRelateInfoVo.setPlace(programVo.getPlace());
        seatRelateInfoVo.setShowTime(programShowTime.getShowTime());
        seatRelateInfoVo.setShowWeekTime(programShowTime.getShowWeekTime());
        // 价位图例：整场读取时就是座位价位的并集；
        // 只读部分排时，某一档可能恰好不在这些排里——但图例不能因此缺一档，
        // 所以把票档自身的价格也并进来（票档价格与座位价格同源，不会多出无效档位）。
        java.util.TreeSet<String> priceSet = new java.util.TreeSet<>(seatVoMap.keySet());
        if (CollectionUtil.isNotEmpty(rowCodes)) {
            for (TicketCategoryVo ticketCategoryVo : ticketCategoryVoList) {
                if (ticketCategoryVo.getPrice() != null) {
                    priceSet.add(ticketCategoryVo.getPrice().toString());
                }
            }
        }
        seatRelateInfoVo.setPriceList(new ArrayList<>(priceSet));
        seatRelateInfoVo.setSeatVoMap(seatVoMap);
        // 版本号给前端做 ETag：座位状态没变时下次请求可以走 304，省掉一次全量座位图传输。
        seatRelateInfoVo.setSeatVersion(getSeatVersion(programVo.getId()));
        return seatRelateInfoVo;
    }

    /**
     * 获取轻量排级未售座位索引（用于不选座快速匹配相邻座位）。
     * 优先从 Redis 缓存读取（大小仅几十 KB）；若缺失则安全回退由 listSeat 加载。
     */
    public Map<String, List<SeatVo>> getRowSeatIndex(Long programId, Long ticketCategoryId) {
        String json = redisCache.get(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_ROW_INDEX,
                programId, ticketCategoryId), String.class);
        if (StringUtil.isEmpty(json)) {
            return Map.of();
        }
        Map<String, List<SeatVo>> rowSeatMap =
                JSON.parseObject(json, new TypeReference<Map<String, List<SeatVo>>>() {
                });
        return rowSeatMap == null ? Map.of() : rowSeatMap;
    }

    /**
     * 更新排级未售座位索引（当不选座自动配座剔除了已锁/已售座位，或成功锁座后刷新索引，避免后续请求反复撞上同一批已售座位）。
     */
    public void updateRowSeatIndex(Long programId, Long ticketCategoryId, Map<String, List<SeatVo>> rowSeatMap,
                                   long expireSeconds) {
        if (rowSeatMap == null) {
            return;
        }
        redisCache.set(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_ROW_INDEX,
                programId, ticketCategoryId), rowSeatMap, expireSeconds, TimeUnit.SECONDS);
    }

    /**
     * 从 Redis 当前未售座位 Hash (PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH) 重新构建排级索引。
     * 用于订单取消/释放回流票后，当旧排级索引已耗尽但实际仍有未售余票时，恢复回流座位的自动配座能力。
     */
    public Map<String, List<SeatVo>> rebuildRowSeatIndexFromNoSoldHash(Long programId, Long ticketCategoryId,
                                                                       long expireSeconds) {
        Map<String, SeatVo> noSoldMap = redisCache.getAllMapForHash(
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH,
                        programId, ticketCategoryId),
                SeatVo.class);
        if (CollectionUtil.isEmpty(noSoldMap)) {
            return Map.of();
        }
        Map<String, List<SeatVo>> rowSeatMap = noSoldMap.values().stream()
                .filter(Objects::nonNull)
                .sorted(Comparator.comparingInt(SeatVo::getRowCode).thenComparingInt(SeatVo::getColCode))
                .collect(Collectors.groupingBy(s -> String.valueOf(s.getRowCode()),
                        LinkedHashMap::new, Collectors.toList()));
        redisCache.set(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_ROW_INDEX,
                programId, ticketCategoryId), rowSeatMap, expireSeconds, TimeUnit.SECONDS);
        return rowSeatMap;
    }
}