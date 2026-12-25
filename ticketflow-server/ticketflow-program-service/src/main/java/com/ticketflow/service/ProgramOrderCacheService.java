package com.ticketflow.service;

import cn.hutool.core.collection.CollectionUtil;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.ticketflow.cache.ProgramCacheCreateOrderData;
import com.ticketflow.cache.ProgramCacheCreateOrderOperate;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.domain.LuaSeat;
import com.ticketflow.domain.LuaTicketCount;
import com.ticketflow.dto.ProgramOrderCreateDto;
import com.ticketflow.dto.SeatDto;
import com.ticketflow.entity.ProgramShowTime;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.RecordType;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.redisson.servicelock.LockType;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.service.domain.CreateOrderTemporaryData;
import com.ticketflow.cache.LocalCacheSeatTopology;
import com.ticketflow.seat.SeatLayoutTopology;
import com.ticketflow.toolkit.UidGenerator;
import com.ticketflow.util.CacheTtlUtil;
import com.ticketflow.vo.ProgramVo;
import com.ticketflow.vo.SeatVo;
import com.ticketflow.vo.TicketCategoryVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static com.ticketflow.constant.Constant.GLIDE_LINE;
import static com.ticketflow.core.DistributedLockConstants.PROGRAM_SEAT_INDEX_LOCK;

/**
 * 下单前的缓存预热与 Lua 参数构造。
 * <p>
 * 冷缓存加载必须在票档本地锁之外完成；锁内只做 Lua 原子扣减。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProgramOrderCacheService {

    private static final int DEFAULT_AUTO_MATCH_RETRY_TIMES = 3;
    private static final long PROGRAM_HASH_MIN_EXPIRE_SECONDS = 1800L;
    private static final long PROGRAM_RECORD_RETAIN_SECONDS = 604800L;
    private static final int READY_KEY_COUNT = 4;

    private final UidGenerator uidGenerator;
    private final RedisCache redisCache;
    private final ProgramCacheCreateOrderOperate programCacheCreateOrderOperate;
    private final ProgramService programService;
    private final ProgramShowTimeService programShowTimeService;
    private final TicketCategoryService ticketCategoryService;
    private final SeatService seatService;
    private final AutoMatchSeatService autoMatchSeatService;
    private final ServiceLockTool serviceLockTool;
    private final SeatBitsetSyncService seatBitsetSyncService;
    private final SeatBitsetService seatBitsetService;
    private final LocalCacheSeatTopology localCacheSeatTopology;

    @Value("${ticketflow.order.auto-match-retry-times:" + DEFAULT_AUTO_MATCH_RETRY_TIMES + "}")
    private int autoMatchRetryTimes = DEFAULT_AUTO_MATCH_RETRY_TIMES;

    /**
     * 按下单参数解析出本次涉及的票档。
     * <p>
     * 两种入参形态：带座位时按座位逐条取票档（同一票档多座位会重复出现，调用方无需去重），
     * 不带座位则退回单一的 {@code ticketCategoryId}。任一 id 不在该场次的票档列表里都直接抛
     * {@code TICKET_CATEGORY_NOT_EXIST}：票档从属于节目，查不到说明下单参数与场次不匹配，
     * 不能悄悄忽略。列表转 Map 时依赖"同一节目下票档 id 唯一"，重复即数据配置错误，快速失败。
     */
    public List<TicketCategoryVo> getTicketCategoryList(ProgramOrderCreateDto dto, Date showTime) {
        List<TicketCategoryVo> result = new ArrayList<>();
        List<TicketCategoryVo> ticketCategoryVoList =
                ticketCategoryService.listTicketCategoryByProgramId(dto.getProgramId(), showTime);
        Map<Long, TicketCategoryVo> ticketCategoryVoMap = ticketCategoryVoList.stream()
                .collect(Collectors.toMap(TicketCategoryVo::getId, vo -> vo));
        List<SeatDto> seatDtoList = dto.getSeatDtoList();
        if (CollectionUtil.isNotEmpty(seatDtoList)) {
            for (SeatDto seatDto : seatDtoList) {
                TicketCategoryVo ticketCategoryVo = ticketCategoryVoMap.get(seatDto.getTicketCategoryId());
                if (ticketCategoryVo == null) {
                    throw new TicketFlowFrameException(BaseCode.TICKET_CATEGORY_NOT_EXIST);
                }
                result.add(ticketCategoryVo);
            }
        } else {
            TicketCategoryVo ticketCategoryVo = ticketCategoryVoMap.get(dto.getTicketCategoryId());
            if (ticketCategoryVo == null) {
                throw new TicketFlowFrameException(BaseCode.TICKET_CATEGORY_NOT_EXIST);
            }
            result.add(ticketCategoryVo);
        }
        return result;
    }

    public void ensureProgramCacheReady(ProgramOrderCreateDto dto) {
        ProgramShowTime showTime = programShowTimeService.getShowTime(dto.getProgramId());
        for (TicketCategoryVo ticketCategory : getTicketCategoryList(dto, showTime.getShowTime())) {
            ensureTicketCategoryCache(dto.getProgramId(), ticketCategory.getId(), showTime.getShowTime());
        }
        programService.preloadUserData(dto.getProgramId());
    }

    public CreateOrderTemporaryData prepareProgramCacheForCreate(ProgramOrderCreateDto dto) {
        return prepareProgramCacheForCreate(dto, false);
    }

    /**
     * 为一次下单准备缓存、构造 Lua 入参，返回本次下单的流水标识与订单号。
     * <p>
     * 两个阶段严格分开：
     * <ol>
     *   <li>准备（幂等）：补齐票档缓存、校验购票人数量、确保限购 key 已就绪；</li>
     *   <li>扣减（原子）：座位、余票、流水、限购全部交给 Lua，Java 侧不再直接改这些数据。</li>
     * </ol>
     * 所有校验都放在 Lua 之前：失败时缓存与库存均未被修改，是代价最低的失败点。
     * 自动配座分支还会在座位冲突时重建索引并有限重试，见下方循环说明。
     *
     * @param cacheReadyVerified true 表示调用方已确保票档缓存就绪，跳过就绪探测
     */
    public CreateOrderTemporaryData prepareProgramCacheForCreate(ProgramOrderCreateDto dto,
                                                                  boolean cacheReadyVerified) {
        ProgramShowTime showTime = programShowTimeService.getShowTime(dto.getProgramId());
        List<TicketCategoryVo> ticketCategories = getTicketCategoryList(dto, showTime.getShowTime());
        if (!cacheReadyVerified) {
            for (TicketCategoryVo ticketCategory : ticketCategories) {
                ensureTicketCategoryCache(dto.getProgramId(), ticketCategory.getId(), showTime.getShowTime());
            }
        }
        Long programId = dto.getProgramId();
        List<SeatDto> seatDtoList = dto.getSeatDtoList();
        List<Long> ticketUserIdList = dto.getTicketUserIdList();
        if (CollectionUtil.isNotEmpty(seatDtoList)) {
            long distinctSeatCount = seatDtoList.stream().map(SeatDto::getId).distinct().count();
            if (distinctSeatCount != seatDtoList.size()) {
                throw new TicketFlowFrameException(BaseCode.SEAT_DUPLICATE);
            }
            if (CollectionUtil.isEmpty(ticketUserIdList)
                    || ticketUserIdList.size() != seatDtoList.size()) {
                throw new TicketFlowFrameException(BaseCode.TICKET_USER_EMPTY);
            }
        }
        int currentPurchaseCount = CollectionUtil.isNotEmpty(seatDtoList)
                ? seatDtoList.size() : dto.getTicketCount();

        ProgramVo programVo = programService.getLocalOnly(programId);
        if (programVo == null) {
            programVo = programService.getWithCache(programId, showTime.getShowTime());
        }
        if (programVo == null || programVo.getPerAccountLimitPurchaseCount() == null) {
            log.error("限购配置缺失，拒绝下单 programId : {}", programId);
            throw new TicketFlowFrameException(BaseCode.CACHE_NOT_READY);
        }
        Integer perAccountLimit = programVo.getPerAccountLimitPurchaseCount();
        if (perAccountLimit > 0) {
            // 限购键必须在 Lua 前就绪；Lua 侧对缺失 key 直接 fail-closed(40039)。
            programService.ensureAccountOrderCountCached(dto.getUserId(), programId);
        }
        String accountOrderCountKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.ACCOUNT_ORDER_COUNT, dto.getUserId(), programId).getRelKey();
        Long orderNumber = uidGenerator.getOrderNumber(dto.getUserId());

        // KEYS 必须与 programDataCreateOrderResolution.lua 头部的 KEYS[1..9] 顺序完全一致：
        // [1] 座位模式（恒为 1）、[2] 未售座位哈希、[3] 锁定座位哈希、[4] 节目 id、[5] 流水哈希、
        // [6] 流水标识（类型_identifierId_userId）、[7] 流水类型、[8] 限购 key、[9] 锁座归属哈希模板。
        // 这是纯位置协议，顺序漂移会让扣减静默作用到别的 key 上，改动时必须两边同步。
        Map<Long, Map<Long, Integer>> denseIdxByCategory = new HashMap<>();
        for (TicketCategoryVo ticketCategory : ticketCategories) {
            Long categoryId = ticketCategory.getId();
            try {
                seatBitsetService.getBitmap(programId, categoryId);
                SeatLayoutTopology topology = localCacheSeatTopology.getOrLoad(programId, categoryId);
                Map<Long, Integer> idxMap = new HashMap<>();
                for (int i = 0; i < topology.size(); i++) {
                    idxMap.put(topology.getSeatId(i), i);
                }
                denseIdxByCategory.put(categoryId, idxMap);
            } catch (Exception e) {
                log.warn("初始化座位位图失败 programId : {} categoryId : {}", programId, categoryId, e);
            }
        }
        List<String> keys = new ArrayList<>();
        String[] data = new String[14];
        JSONArray remainNumberData = new JSONArray();
        JSONArray addSeatData = new JSONArray();
        if (CollectionUtil.isNotEmpty(seatDtoList)) {
            keys.add("1");
            for (int i = 0; i < seatDtoList.size(); i++) {
                seatDtoList.get(i).setTicketUserId(ticketUserIdList.get(i));
            }
            Map<Long, List<SeatDto>> groupedSeats = seatDtoList.stream()
                    .collect(Collectors.groupingBy(SeatDto::getTicketCategoryId,
                            LinkedHashMap::new, Collectors.toList()));
            for (Map.Entry<Long, List<SeatDto>> entry : groupedSeats.entrySet()) {
                Long ticketCategoryId = entry.getKey();
                int ticketCount = entry.getValue().size();
                LuaTicketCount remainNumber = new LuaTicketCount();
                remainNumber.setProgramTicketRemainNumberHashKey(RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_TICKET_REMAIN_NUMBER_HASH_RESOLUTION,
                        programId, ticketCategoryId).getRelKey());
                remainNumber.setSeatLockHashKey(RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH,
                        programId, ticketCategoryId).getRelKey());
                remainNumber.setTicketCategoryId(String.valueOf(ticketCategoryId));
                remainNumber.setTicketCount((long) ticketCount);
                remainNumberData.add(remainNumber);

                JSONObject seatData = new JSONObject();
                seatData.put("seatNoSoldHashKey", RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH,
                        programId, ticketCategoryId).getRelKey());
                seatData.put("seatLockHashKey", RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH,
                        programId, ticketCategoryId).getRelKey());
                seatData.put("seatSoldHashKey", RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_SOLD_RESOLUTION_HASH,
                        programId, ticketCategoryId).getRelKey());
                Map<Long, Integer> denseMap = denseIdxByCategory.getOrDefault(ticketCategoryId, Map.of());
                seatData.put("seatDataList", JSON.toJSONString(entry.getValue().stream()
                        .map(seat -> attachDenseIdx(toLuaSeat(seat), denseMap))
                        .toList()));
                addSeatData.add(seatData);
            }
        } else {
            Long ticketCategoryId = dto.getTicketCategoryId();
            LuaTicketCount remainNumber = new LuaTicketCount();
            remainNumber.setProgramTicketRemainNumberHashKey(RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_TICKET_REMAIN_NUMBER_HASH_RESOLUTION,
                    programId, ticketCategoryId).getRelKey());
            remainNumber.setSeatLockHashKey(RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH,
                    programId, ticketCategoryId).getRelKey());
            remainNumber.setTicketCategoryId(String.valueOf(ticketCategoryId));
            remainNumber.setTicketCount(dto.getTicketCount().longValue());
            remainNumberData.add(remainNumber);
            keys.add("1");
        }
        keys.add(RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH));
        keys.add(RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH));
        keys.add(String.valueOf(programId));
        keys.add(RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_RECORD));
        Long identifierId = uidGenerator.getUid();
        keys.add(RecordType.REDUCE.getValue() + GLIDE_LINE + identifierId
                + GLIDE_LINE + dto.getUserId());
        keys.add(RecordType.REDUCE.getValue());
        keys.add(accountOrderCountKey);
        keys.add(RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_SEAT_LOCK_OWNER));

        // data 下标与 ARGV 一一对应（data[i] → ARGV[i+1]）：0 票档数据、1 座位数据（两个分支各自赋值）、
        // 2 购票人 id、3 限购数（0 表示不限购）、4 本次购买数、5 座位/余票 TTL、6 流水 TTL、
        // 7 订单号、8 座位图版本号 key、9 用户 id。5/6 只在 Lua 新建 hash 时补设，已有 key 不会被续期。
        data[0] = JSON.toJSONString(remainNumberData);
        data[2] = JSON.toJSONString(ticketUserIdList.stream().map(String::valueOf).toList());
        data[3] = String.valueOf(perAccountLimit);
        data[4] = String.valueOf(currentPurchaseCount);
        long cacheExpireSeconds = Math.max(
                CacheTtlUtil.calculateExpireSeconds(showTime.getShowTime()),
                PROGRAM_HASH_MIN_EXPIRE_SECONDS);
        data[5] = String.valueOf(cacheExpireSeconds);
        data[6] = String.valueOf(cacheExpireSeconds + PROGRAM_RECORD_RETAIN_SECONDS);
        data[7] = String.valueOf(orderNumber);
        // 座位图版本号 key 模板（含两个 %s）：Lua 侧每次座位迁移自增，供选座页增量拉取。
        data[8] = RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_SEAT_VERSION);
        // 用户 id 写进流水：孤儿锁座回收需要它走 user_id 索引点查订单，避免广播 16 张表。
        data[9] = String.valueOf(dto.getUserId());
        // 位图主链路参数：可售位图 / 已售位图 / 票档锁定归属 key 模板（%s 为 programId / ticketCategoryId）
        data[10] = RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_SEAT_AVAIL_BITMAP);
        data[11] = RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_SEAT_SOLD_BITMAP);
        data[12] = RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_SEAT_LOCK_OWNER_CATEGORY);
        data[13] = RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_SEAT_VERSION);

        ProgramCacheCreateOrderData result;
        if (CollectionUtil.isNotEmpty(seatDtoList)) {
            data[1] = JSON.toJSONString(addSeatData);
            result = operateWithRebuild(keys, data, programId, ticketCategories, showTime.getShowTime());
        } else {
            Long ticketCategoryId = dto.getTicketCategoryId();
            Integer ticketCount = dto.getTicketCount();
            RLock indexLock = serviceLockTool.getLock(LockType.Reentrant,
                    PROGRAM_SEAT_INDEX_LOCK,
                    new String[]{String.valueOf(programId), String.valueOf(ticketCategoryId)});
            // 索引锁只决定"谁可以回写索引"，不是下单前置条件：1 秒内拿不到也继续，
            // 此时索引只读不写（回写处统一判断 indexModified && indexLocked），避免覆盖别人的更新。
            boolean indexLocked = serviceLockTool.tryLock(
                    indexLock, "PROGRAM_SEAT_INDEX_LOCK", 1, TimeUnit.SECONDS);
            try {
                Map<String, List<SeatVo>> rowSeatMap = seatService.getRowSeatIndex(programId, ticketCategoryId);
                if (CollectionUtil.isEmpty(rowSeatMap) && indexLocked) {
                    seatService.listSeat(programId, ticketCategoryId,
                            CacheTtlUtil.calculateExpireSeconds(showTime.getShowTime()), TimeUnit.SECONDS);
                    rowSeatMap = seatService.getRowSeatIndex(programId, ticketCategoryId);
                } else if (CollectionUtil.isEmpty(rowSeatMap)) {
                    rowSeatMap = seatService.rebuildRowSeatIndexFromNoSoldHash(
                            programId, ticketCategoryId, cacheExpireSeconds);
                }
                Map<String, List<SeatVo>> localRowSeatMap = new LinkedHashMap<>();
                if (CollectionUtil.isNotEmpty(rowSeatMap)) {
                    rowSeatMap.forEach((key, value) -> localRowSeatMap.put(key, new ArrayList<>(value)));
                }
                result = null;
                boolean indexModified = false;
                boolean rebuiltFromNoSold = false;
                // 自动配座是"读索引 → 挑座 → Lua 扣减"的乐观流程，座位可能在两步之间被别人锁走，
                // 所以冲突时把冲突座位从本地索引移除后重试，共 autoMatchRetryTimes + 1 次。
                // 索引只从 no-sold 哈希重建一次：再多也解决不了并发争抢，只会放大 Redis 读压力。
                for (int attempt = 0; attempt <= autoMatchRetryTimes; attempt++) {
                    List<SeatVo> matchedSeats = autoMatchSeatService.matchAdjacentSeatsInRowMap(
                            localRowSeatMap, ticketCount);
                    if (matchedSeats.size() < ticketCount && !rebuiltFromNoSold) {
                        rebuiltFromNoSold = true;
                        Map<String, List<SeatVo>> rebuiltMap =
                                seatService.rebuildRowSeatIndexFromNoSoldHash(
                                        programId, ticketCategoryId, cacheExpireSeconds);
                        if (CollectionUtil.isNotEmpty(rebuiltMap)) {
                            localRowSeatMap.clear();
                            rebuiltMap.forEach((key, value) ->
                                    localRowSeatMap.put(key, new ArrayList<>(value)));
                            indexModified = false;
                            matchedSeats = autoMatchSeatService.matchAdjacentSeatsInRowMap(
                                    localRowSeatMap, ticketCount);
                        }
                    }
                    if (matchedSeats.size() < ticketCount) {
                        if (indexModified && indexLocked) {
                            seatService.updateRowSeatIndex(programId, ticketCategoryId,
                                    localRowSeatMap, cacheExpireSeconds);
                        }
                        throw new TicketFlowFrameException(BaseCode.SEAT_OCCUPY);
                    }
                    JSONArray autoMatchSeats = new JSONArray();
                    JSONObject seatData = new JSONObject();
                    seatData.put("seatNoSoldHashKey", RedisKeyBuild.createRedisKey(
                            RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH,
                            programId, ticketCategoryId).getRelKey());
                    seatData.put("seatLockHashKey", RedisKeyBuild.createRedisKey(
                            RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH,
                            programId, ticketCategoryId).getRelKey());
                    seatData.put("seatSoldHashKey", RedisKeyBuild.createRedisKey(
                            RedisKeyManage.PROGRAM_SEAT_SOLD_RESOLUTION_HASH,
                            programId, ticketCategoryId).getRelKey());
                    // 购票人数量必须覆盖座位数：上游校验（ProgramOrderCreateParamCheckHandler）已拦，
                    // 这里再兜一层并抛业务码 —— 越界在这里表现为 IndexOutOfBoundsException(500)，
                    // 而此时 Lua 还没执行、库存未扣，是最便宜的失败点。
                    if (ticketUserIdList.size() < matchedSeats.size()) {
                        throw new TicketFlowFrameException(BaseCode.TICKET_USER_COUNT_UNEQUAL_SEAT_COUNT);
                    }
                    List<LuaSeat> matchedSeatList = new ArrayList<>(matchedSeats.size());
                    Map<Long, Integer> denseMap = denseIdxByCategory.getOrDefault(ticketCategoryId, Map.of());
                    for (int i = 0; i < matchedSeats.size(); i++) {
                        SeatVo seatVo = matchedSeats.get(i);
                        LuaSeat luaSeat = toLuaSeat(seatVo);
                        luaSeat.setTicketUserId(String.valueOf(ticketUserIdList.get(i)));
                        attachDenseIdx(luaSeat, denseMap);
                        matchedSeatList.add(luaSeat);
                    }
                    seatData.put("seatDataList", JSON.toJSONString(matchedSeatList));
                    autoMatchSeats.add(seatData);
                    data[1] = JSON.toJSONString(autoMatchSeats);
                    result = operateWithRebuild(keys, data, programId, ticketCategories, showTime.getShowTime());
                    Integer resultCode = result == null ? null : result.getCode();
                    if (isSeatRaceError(resultCode)) {
                        removeMatchedSeats(localRowSeatMap, matchedSeats);
                        indexModified = true;
                        log.info("自动匹配座位被并发抢占 重试中 节目id : {} 票档id : {} 尝试次数 : {}",
                                programId, ticketCategoryId, attempt + 1);
                        continue;
                    }
                    if (Objects.equals(resultCode, BaseCode.SUCCESS.getCode())) {
                        removeMatchedSeats(localRowSeatMap, matchedSeats);
                        indexModified = true;
                    }
                    break;
                }
                if (indexModified && indexLocked) {
                    seatService.updateRowSeatIndex(programId, ticketCategoryId,
                            localRowSeatMap, cacheExpireSeconds);
                }
            } finally {
                if (indexLocked && indexLock.isHeldByCurrentThread()) {
                    indexLock.unlock();
                }
            }
        }
        if (result == null || !Objects.equals(result.getCode(), BaseCode.SUCCESS.getCode())) {
            throw new TicketFlowFrameException(Objects.requireNonNull(
                    BaseCode.getRc(result == null ? null : result.getCode())));
        }
        syncLockedSeatsToBitset(programId, ticketCategoryIdOf(dto), result, orderNumber);
        return new CreateOrderTemporaryData(identifierId, orderNumber, result.getPurchaseSeatList());
    }

    private void ensureTicketCategoryCache(Long programId, Long ticketCategoryId, Date showTime) {
        // “就绪”按 key 粒度判断，不要求四个 key 同时存在：座位三区（未售/锁定/已售）
        // 任一存在即认为座位缓存已建，余票 key 单独判断。
        // 探测返回条数不足时按未就绪处理——宁可多建一次，也不让下单撞上空缓存。
        List<Boolean> existsList = redisCache.hasKeys(List.of(
                RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH, programId, ticketCategoryId),
                RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH, programId, ticketCategoryId),
                RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_SOLD_RESOLUTION_HASH, programId, ticketCategoryId),
                RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_TICKET_REMAIN_NUMBER_HASH_RESOLUTION,
                        programId, ticketCategoryId)));
        if (existsList == null || existsList.size() < READY_KEY_COUNT) {
            log.warn("缓存就绪探测返回条数不足，按未就绪处理 programId : {} ticketCategoryId : {}",
                    programId, ticketCategoryId);
            existsList = List.of(false, false, false, false);
        }
        boolean seatCached = Boolean.TRUE.equals(existsList.get(0))
                || Boolean.TRUE.equals(existsList.get(1))
                || Boolean.TRUE.equals(existsList.get(2));
        if (!seatCached) {
            seatService.listSeat(programId, ticketCategoryId,
                    CacheTtlUtil.calculateExpireSeconds(showTime), TimeUnit.SECONDS);
        }
        if (!Boolean.TRUE.equals(existsList.get(3))) {
            ticketCategoryService.getRedisRemainNumber(programId, ticketCategoryId);
        }
    }

    private LuaSeat toLuaSeat(SeatDto seatDto) {
        LuaSeat seat = new LuaSeat();
        seat.setId(String.valueOf(seatDto.getId()));
        seat.setTicketCategoryId(String.valueOf(seatDto.getTicketCategoryId()));
        seat.setTicketUserId(seatDto.getTicketUserId() == null
                ? null : String.valueOf(seatDto.getTicketUserId()));
        seat.setRowCode(seatDto.getRowCode());
        seat.setColCode(seatDto.getColCode());
        seat.setPrice(seatDto.getPrice());
        return seat;
    }

    private LuaSeat toLuaSeat(SeatVo seatVo) {
        LuaSeat seat = new LuaSeat();
        seat.setId(String.valueOf(seatVo.getId()));
        seat.setProgramId(String.valueOf(seatVo.getProgramId()));
        seat.setTicketCategoryId(String.valueOf(seatVo.getTicketCategoryId()));
        seat.setTicketUserId(seatVo.getTicketUserId() == null
                ? null : String.valueOf(seatVo.getTicketUserId()));
        seat.setRowCode(seatVo.getRowCode());
        seat.setColCode(seatVo.getColCode());
        seat.setSeatType(seatVo.getSeatType());
        seat.setSeatTypeName(seatVo.getSeatTypeName());
        seat.setPrice(seatVo.getPrice());
        seat.setSellStatus(seatVo.getSellStatus());
        return seat;
    }

    /**
     * 执行 Lua 扣减；若整段缓存缺失（CACHE_NOT_READY），重建一次后重试。
     * <p>
     * 只重试一次：重建后仍不就绪说明是配置或数据问题，继续重试只会把压力放大到下游。
     */
    private ProgramCacheCreateOrderData operateWithRebuild(List<String> keys, String[] data,
                                                           Long programId,
                                                           List<TicketCategoryVo> ticketCategories,
                                                           Date showTime) {
        ProgramCacheCreateOrderData result =
                programCacheCreateOrderOperate.programCacheOperate(keys, data);
        if (!Objects.equals(result.getCode(), BaseCode.CACHE_NOT_READY.getCode())) {
            return result;
        }
        log.warn("下单时座位/余票缓存整段缺失，重建缓存后重试一次 节目id : {}", programId);
        for (TicketCategoryVo ticketCategory : ticketCategories) {
            ensureTicketCategoryCache(programId, ticketCategory.getId(), showTime);
        }
        return programCacheCreateOrderOperate.programCacheOperate(keys, data);
    }

    private boolean isSeatRaceError(Integer code) {
        return Objects.equals(code, BaseCode.SEAT_NOT_EXIST.getCode())
                || Objects.equals(code, BaseCode.SEAT_LOCK.getCode())
                || Objects.equals(code, BaseCode.SEAT_SOLD.getCode());
    }

    private void removeMatchedSeats(Map<String, List<SeatVo>> rowSeatMap, List<SeatVo> matchedSeats) {
        for (SeatVo seatVo : matchedSeats) {
            List<SeatVo> rowList = rowSeatMap.get(String.valueOf(seatVo.getRowCode()));
            if (rowList != null) {
                rowList.removeIf(seat -> Objects.equals(seat.getId(), seatVo.getId()));
            }
        }
    }

    private Long ticketCategoryIdOf(ProgramOrderCreateDto dto) {
        if (CollectionUtil.isNotEmpty(dto.getSeatDtoList())) {
            return dto.getSeatDtoList().get(0).getTicketCategoryId();
        }
        return dto.getTicketCategoryId();
    }

    private void syncLockedSeatsToBitset(Long programId, Long fallbackCategoryId,
                                        ProgramCacheCreateOrderData result, Long orderNumber) {
        if (result == null || CollectionUtil.isEmpty(result.getPurchaseSeatList())) {
            return;
        }
        Map<Long, List<Long>> byCategory = result.getPurchaseSeatList().stream()
                .collect(Collectors.groupingBy(
                        seat -> seat.getTicketCategoryId() == null
                                ? fallbackCategoryId : seat.getTicketCategoryId(),
                        Collectors.mapping(com.ticketflow.domain.PurchaseSeat::getId, Collectors.toList())));
        byCategory.forEach((categoryId, seatIds) -> {
            try {
                seatBitsetSyncService.syncBySeatIds(programId, categoryId, seatIds, 2, orderNumber);
            } catch (Exception e) {
                log.warn("同步锁座位图失败 programId : {} categoryId : {}", programId, categoryId, e);
            }
        });
    }

    private LuaSeat attachDenseIdx(LuaSeat seat, Map<Long, Integer> denseMap) {
        if (seat == null || seat.getId() == null) {
            return seat;
        }
        try {
            seat.setDenseIdx(denseMap.get(Long.valueOf(seat.getId())));
        } catch (NumberFormatException ignored) {
            seat.setDenseIdx(null);
        }
        return seat;
    }
}