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
import org.redisson.api.RLock;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
        return programSeatCacheData.getData(keys, new String[]{});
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

        List<SeatVo> seatVos = new ArrayList<>();
        for (TicketCategoryVo ticketCategoryVo : ticketCategoryVoList) {
            seatVos.addAll(listSeat(seatListDto.getProgramId(), ticketCategoryVo.getId(),
                    CacheTtlUtil.calculateExpireSeconds(programShowTime.getShowTime()), TimeUnit.SECONDS));
        }

        Map<String, List<SeatVo>> seatVoMap =
                seatVos.stream().collect(Collectors.groupingBy(seatVo -> seatVo.getPrice().toString()));
        seatRelateInfoVo.setProgramId(programVo.getId());
        seatRelateInfoVo.setPlace(programVo.getPlace());
        seatRelateInfoVo.setShowTime(programShowTime.getShowTime());
        seatRelateInfoVo.setShowWeekTime(programShowTime.getShowWeekTime());
        seatRelateInfoVo.setPriceList(seatVoMap.keySet().stream().sorted().collect(Collectors.toList()));
        seatRelateInfoVo.setSeatVoMap(seatVoMap);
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
