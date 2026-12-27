package com.ticketflow.program.service.order;

import com.ticketflow.program.service.program.ProgramService;
import com.ticketflow.program.service.program.ShowTimeService;
import com.ticketflow.program.service.program.TicketCategoryService;
import com.ticketflow.program.service.seat.AutoMatchSeatService;
import com.ticketflow.program.service.seat.SeatBitsetService;
import com.ticketflow.program.service.seat.SeatService;

import cn.hutool.core.collection.CollectionUtil;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.ticketflow.program.cache.operate.CreateOrderCacheData;
import com.ticketflow.program.cache.operate.CreateOrderCacheOperate;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.program.domain.LuaSeat;
import com.ticketflow.program.domain.PurchaseSeat;
import com.ticketflow.program.domain.LuaTicketCount;
import com.ticketflow.program.dto.ProgramOrderCreateDto;
import com.ticketflow.contract.dto.SeatDto;
import com.ticketflow.program.entity.ProgramShowTime;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.RecordType;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.program.domain.CreateOrderTemporaryData;
import com.ticketflow.program.cache.local.LocalCacheSeatTopology;
import com.ticketflow.program.seat.SeatLayoutTopology;
import com.ticketflow.idgenerator.UidGenerator;
import com.ticketflow.program.util.CacheTtlUtil;
import com.ticketflow.program.vo.ProgramVo;
import com.ticketflow.contract.vo.TicketCategoryVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import static com.ticketflow.constant.Constant.GLIDE_LINE;

/**
 * 下单前的缓存预热与 Lua 参数构造。
 * <p>
 * 冷缓存加载必须在票档本地锁之外完成；锁内只做 Lua 原子扣减。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderCacheService {

    private static final long PROGRAM_HASH_MIN_EXPIRE_SECONDS = 1800L;
    private static final long PROGRAM_RECORD_RETAIN_SECONDS = 604800L;
    private static final int READY_KEY_COUNT = 4;

    private final UidGenerator uidGenerator;
    private final RedisCache redisCache;
    private final CreateOrderCacheOperate createOrderCacheOperate;
    private final ProgramService programService;
    private final ShowTimeService showTimeService;
    private final TicketCategoryService ticketCategoryService;
    private final SeatService seatService;
    private final AutoMatchSeatService autoMatchSeatService;
    private final ServiceLockTool serviceLockTool;
    private final SeatBitsetService seatBitsetService;
    private final LocalCacheSeatTopology localCacheSeatTopology;



    /**
     * 按下单参数解析出本次涉及的票档。
     * <p>
     * 两种入参形态：带座位时按座位逐条取票档（同一票档多座位会重复出现，调用方无需去重），
     * 不带座位则退回单一的 {@code ticketCategoryId}。任一 id 不在该场次的票档列表里都直接抛
     * {@code TICKET_CATEGORY_NOT_EXIST}：票档从属于节目，查不到说明下单参数与场次不匹配，
     * 不能悄悄忽略。列表转 Map 时依赖"同一节目下票档 id 唯一"，重复即数据配置错误，快速失败。
     * @throws TicketFlowFrameException 票档不在该场次票档列表中（{@code TICKET_CATEGORY_NOT_EXIST}）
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

    /**
     * 确保下单所需缓存就绪：补齐涉及的票档缓存并预热节目用户/限购数据。
     *
     * @param dto 下单参数
     */
    public void ensureProgramCacheReady(ProgramOrderCreateDto dto) {
        ProgramShowTime showTime = showTimeService.getShowTime(dto.getProgramId());
        for (Long categoryId : distinctCategoryIds(getTicketCategoryList(dto, showTime.getShowTime()))) {
            ensureTicketCategoryCache(dto.getProgramId(), categoryId, showTime.getShowTime());
        }
        programService.preloadUserData(dto.getProgramId());
    }

    /**
     * 为下单准备缓存并构造 Lua 入参（默认会做票档缓存就绪探测）。
     *
     * @param dto 下单参数
     * @return 下单临时数据（流水标识与订单号）
     */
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
     * @throws TicketFlowFrameException 座位重复/被占用、购票人异常或缓存未就绪（{@code SEAT_DUPLICATE}、{@code SEAT_OCCUPY}、{@code TICKET_USER_EMPTY}、{@code CACHE_NOT_READY} 等）
     */
    public CreateOrderTemporaryData prepareProgramCacheForCreate(ProgramOrderCreateDto dto,
                                                                  boolean cacheReadyVerified) {
        ProgramShowTime showTime = showTimeService.getShowTime(dto.getProgramId());
        List<TicketCategoryVo> ticketCategories = getTicketCategoryList(dto, showTime.getShowTime());
        if (!cacheReadyVerified) {
            for (Long categoryId : distinctCategoryIds(ticketCategories)) {
                ensureTicketCategoryCache(dto.getProgramId(), categoryId, showTime.getShowTime());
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
        // 限购计数已由下单校验链 DetailCheckHandler 预热并校验；Lua 侧缺失 key 仍 fail-closed
        String accountOrderCountKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.ACCOUNT_ORDER_COUNT, dto.getUserId(), programId).getRelKey();
        Long orderNumber = uidGenerator.getOrderNumber(dto.getUserId());

        // KEYS 必须与 programDataCreateOrderResolution.lua 头部的 KEYS[1..9] 顺序完全一致：
        // [1] type（恒为 1）、[2..3] 未使用占位、[4] 节目 id、[5] 流水哈希、
        // [6] 流水标识（类型_identifierId_userId）、[7] 流水类型、[8] 限购 key、[9] 未使用占位。
        // 这是纯位置协议，顺序漂移会让扣减静默作用到别的 key 上，改动时必须两边同步。
        Map<Long, SeatLayoutTopology> topologyByCategory = new HashMap<>();
        for (Long categoryId : distinctCategoryIds(ticketCategories)) {
            try {
                SeatLayoutTopology topology = localCacheSeatTopology.getOrLoad(programId, categoryId);
                if (topology != null) {
                    topologyByCategory.put(categoryId, topology);
                }
            } catch (Exception e) {
                log.warn("加载座位拓扑失败 programId : {} categoryId : {}", programId, categoryId, e);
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
                remainNumber.setTicketCategoryId(String.valueOf(ticketCategoryId));
                remainNumber.setTicketCount((long) ticketCount);
                remainNumberData.add(remainNumber);

                JSONObject seatData = new JSONObject();
                SeatLayoutTopology topology = topologyByCategory.get(ticketCategoryId);
                seatData.put("seatDataList", JSON.toJSONString(entry.getValue().stream()
                        .map(seat -> attachTopology(toLuaSeat(seat), topology))
                        .toList()));
                addSeatData.add(seatData);
            }
        } else {
            Long ticketCategoryId = dto.getTicketCategoryId();
            LuaTicketCount remainNumber = new LuaTicketCount();
            remainNumber.setProgramTicketRemainNumberHashKey(RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_TICKET_REMAIN_NUMBER_HASH_RESOLUTION,
                    programId, ticketCategoryId).getRelKey());
            remainNumber.setTicketCategoryId(String.valueOf(ticketCategoryId));
            remainNumber.setTicketCount(dto.getTicketCount().longValue());
            remainNumberData.add(remainNumber);
            keys.add("1");
        }
        keys.add("0");
        keys.add("0");
        keys.add(String.valueOf(programId));
        keys.add(RedisKeyBuild.getRedisKey(RedisKeyManage.PROGRAM_RECORD));
        Long identifierId = uidGenerator.getUid();
        keys.add(RecordType.REDUCE.getValue() + GLIDE_LINE + identifierId
                + GLIDE_LINE + dto.getUserId());
        keys.add(RecordType.REDUCE.getValue());
        keys.add(accountOrderCountKey);
        keys.add("0");

        // data 下标与 ARGV 一一对应（data[i] → ARGV[i+1]）：0 票档数据、1 座位数据（两个分支各自赋值）、
        // 2 购票人 id、3 限购数（0 表示不限购）、4 本次购买数、5 座位/余票 TTL、6 流水 TTL、
        // 7 订单号、8 座位图版本号 key、9 用户 id、10 可售位图模板、11 已售位图模板、
        // 12 票档 owner_cat 模板、13 座位图版本 key 模板。
        // 5/6 只在 Lua 新建 hash 时补设，已有 key 不会被续期。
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

        CreateOrderCacheData result;
        if (CollectionUtil.isNotEmpty(seatDtoList)) {
            data[1] = JSON.toJSONString(addSeatData);
            result = operateWithRebuild(keys, data, programId, ticketCategories, showTime.getShowTime());
        } else {
            Long ticketCategoryId = dto.getTicketCategoryId();
            Integer ticketCount = dto.getTicketCount();
            if (ticketUserIdList.size() < ticketCount) {
                throw new TicketFlowFrameException(BaseCode.TICKET_USER_COUNT_UNEQUAL_SEAT_COUNT);
            }
            SeatLayoutTopology topology;
            try {
                topology = localCacheSeatTopology.getOrLoad(programId, ticketCategoryId);
            } catch (Exception e) {
                log.warn("加载座位拓扑失败 programId : {} categoryId : {}", programId, ticketCategoryId, e);
                topology = null;
            }
            if (topology == null || topology.size() == 0) {
                throw new TicketFlowFrameException(BaseCode.CACHE_NOT_READY);
            }
            // 自动配座由 Lua 基于 avail_bm 连续段扫描完成；只传密集序座位 id，元数据由 Java 回填
            JSONObject seatData = new JSONObject();
            seatData.put("autoMode", true);
            seatData.put("autoCount", ticketCount);
            seatData.put("ticketCategoryId", String.valueOf(ticketCategoryId));
            seatData.put("segments", topology.getTopologyDescriptor());
            seatData.put("seatIds", topology.getSeatIdsCsv());
            JSONArray autoMatchSeats = new JSONArray();
            autoMatchSeats.add(seatData);
            data[1] = JSON.toJSONString(autoMatchSeats);
            result = operateWithRebuild(keys, data, programId, ticketCategories, showTime.getShowTime());
            if (result != null && Objects.equals(result.getCode(), BaseCode.SEAT_OCCUPY.getCode())) {
                throw new TicketFlowFrameException(BaseCode.SEAT_OCCUPY);
            }
        }
        if (result == null || !Objects.equals(result.getCode(), BaseCode.SUCCESS.getCode())) {
            throw new TicketFlowFrameException(Objects.requireNonNull(
                    BaseCode.getRc(result == null ? null : result.getCode())));
        }
        List<PurchaseSeat> purchaseSeatList = result.getPurchaseSeatList();
        if (CollectionUtil.isEmpty(seatDtoList) && CollectionUtil.isNotEmpty(purchaseSeatList)) {
            enrichAutoMatchedSeats(programId, purchaseSeatList, topologyByCategory);
        }
        return new CreateOrderTemporaryData(identifierId, orderNumber, purchaseSeatList);
    }

    private void enrichAutoMatchedSeats(Long programId, List<PurchaseSeat> seats,
                                        Map<Long, SeatLayoutTopology> topologyByCategory) {
        for (PurchaseSeat seat : seats) {
            if (seat == null || seat.getId() == null || seat.getTicketCategoryId() == null) {
                continue;
            }
            SeatLayoutTopology topology = topologyByCategory.get(seat.getTicketCategoryId());
            if (topology == null) {
                continue;
            }
            Integer denseIdx = topology.getDenseIdx(seat.getId());
            if (denseIdx == null) {
                continue;
            }
            if (seat.getProgramId() == null) {
                seat.setProgramId(programId);
            }
            if (seat.getRowCode() == null) {
                seat.setRowCode(topology.getRowCode(denseIdx));
            }
            if (seat.getColCode() == null) {
                seat.setColCode(topology.getColCode(denseIdx));
            }
            if (seat.getSeatType() == null) {
                seat.setSeatType(topology.getSeatType(denseIdx));
            }
            if (seat.getPrice() == null) {
                seat.setPrice(java.math.BigDecimal.valueOf(topology.getPriceCents(denseIdx))
                        .movePointLeft(2));
            }
        }
    }

    private List<Long> distinctCategoryIds(List<TicketCategoryVo> ticketCategories) {
        LinkedHashMap<Long, TicketCategoryVo> distinct = new LinkedHashMap<>();
        for (TicketCategoryVo ticketCategory : ticketCategories) {
            if (ticketCategory != null && ticketCategory.getId() != null) {
                distinct.putIfAbsent(ticketCategory.getId(), ticketCategory);
            }
        }
        return new ArrayList<>(distinct.keySet());
    }

    private void ensureTicketCategoryCache(Long programId, Long ticketCategoryId, Date showTime) {
        RedisKeyBuild remainKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_TICKET_REMAIN_NUMBER_HASH_RESOLUTION, programId, ticketCategoryId);
        RedisKeyBuild availKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_AVAIL_BITMAP, programId, ticketCategoryId);
        List<Boolean> existsList = redisCache.hasKeys(List.of(availKey, remainKey));
        if (existsList == null || existsList.size() < 2) {
            existsList = List.of(false, false);
        }
        if (!Boolean.TRUE.equals(existsList.get(0))) {
            seatBitsetService.ensureInitialized(programId, ticketCategoryId);
        }
        if (!Boolean.TRUE.equals(existsList.get(1))) {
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

    /**
     * 执行 Lua 扣减；若整段缓存缺失（CACHE_NOT_READY），重建一次后重试。
     * <p>
     * 只重试一次：重建后仍不就绪说明是配置或数据问题，继续重试只会把压力放大到下游。
     */
    private CreateOrderCacheData operateWithRebuild(List<String> keys, String[] data,
                                                           Long programId,
                                                           List<TicketCategoryVo> ticketCategories,
                                                           Date showTime) {
        CreateOrderCacheData result =
                createOrderCacheOperate.createOrder(keys, data);
        if (!Objects.equals(result.getCode(), BaseCode.CACHE_NOT_READY.getCode())) {
            return result;
        }
        log.warn("下单时座位/余票缓存整段缺失，重建缓存后重试一次 节目id : {}", programId);
        for (Long categoryId : distinctCategoryIds(ticketCategories)) {
            ensureTicketCategoryCache(programId, categoryId, showTime);
        }
        return createOrderCacheOperate.createOrder(keys, data);
    }





    private LuaSeat attachTopology(LuaSeat seat, SeatLayoutTopology topology) {
        if (seat == null || seat.getId() == null || topology == null) {
            return seat;
        }
        try {
            Integer denseIdx = topology.getDenseIdx(Long.valueOf(seat.getId()));
            if (denseIdx == null) {
                return seat;
            }
            seat.setDenseIdx(denseIdx);
            if (seat.getPrice() != null) {
                seat.setExpectedPrice(java.math.BigDecimal.valueOf(topology.getPriceCents(denseIdx))
                        .movePointLeft(2));
            }
            if (seat.getRowCode() == null) {
                seat.setRowCode(topology.getRowCode(denseIdx));
            }
            if (seat.getColCode() == null) {
                seat.setColCode(topology.getColCode(denseIdx));
            }
            if (seat.getSeatType() == null) {
                seat.setSeatType(topology.getSeatType(denseIdx));
            }
        } catch (NumberFormatException ignored) {
            // 非数字 seatId 无法映射位图下标，交给 Lua 按非法座位处理
        }
        return seat;
    }
}
