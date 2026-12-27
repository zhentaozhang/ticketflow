package com.ticketflow.order.service.waitlist;

import com.ticketflow.api.ApiResponse;
import com.ticketflow.contract.client.ProgramClient;
import com.ticketflow.contract.client.UserClient;
import com.ticketflow.contract.dto.TicketCategoryListDto;
import com.ticketflow.contract.dto.TicketUserListDto;
import com.ticketflow.contract.vo.TicketCategoryDetailVo;
import com.ticketflow.contract.vo.TicketUserVo;
import com.ticketflow.order.domain.ProgramSyncPayload;
import com.ticketflow.order.domain.SeatIdAndTicketUserIdDomain;
import com.ticketflow.order.mapper.ProgramSyncMapper;
import com.ticketflow.order.service.ticket.TicketService;

import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.contract.domain.WaitlistMatchResult;
import com.ticketflow.order.dto.WaitlistCancelDto;
import com.ticketflow.order.dto.WaitlistCreateDto;
import com.ticketflow.contract.client.PayClient;
import com.ticketflow.contract.dto.WaitlistPayBillDto;
import com.ticketflow.order.entity.Order;
import com.ticketflow.order.entity.OrderTicketUser;
import com.ticketflow.order.entity.WaitlistOrder;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.OrderVersion;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.order.mapper.OrderTicketUserMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.order.mapper.WaitlistOrderMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.idgenerator.UidGenerator;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import com.ticketflow.util.DateUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 候补订单服务：创建、取消、列表与暗池队列维护。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WaitlistService {

    private static final RedisScript<Long> ZADD_SCRIPT = createLongScript("lua/waitlistZadd.lua");
    private static final RedisScript<Long> ZREM_SCRIPT = createLongScript("lua/waitlistZrem.lua");
    /** 候补默认有效期：30 分钟未兑现自动过期。 */
    private static final long DEFAULT_EXPIRE_MINUTES = 30L;

    private final WaitlistOrderMapper waitlistOrderMapper;
    private final UidGenerator uidGenerator;
    private final RedisCache redisCache;
    private final OrderMapper orderMapper;
    private final OrderTicketUserMapper orderTicketUserMapper;
    private final TicketService ticketService;
    private final PayClient payClient;
    private final ProgramClient programClient;
    private final UserClient userClient;
    private final ProgramSyncMapper programSyncMapper;

    /** 单笔候补最多购票数，防超大数量刷单/占位 */
    @Autowired(required = false)
    private MeterRegistry meterRegistry;

    @Value("${ticketflow.waitlist.max-ticket-count:10}")
    private int maxTicketCount = 10;

    /** 候补最长有效期（分钟），避免长期占用队列 */
    @Value("${ticketflow.waitlist.max-expire-minutes:1440}")
    private long maxExpireMinutes = 1440L;

    /**
     * 创建候补订单：校验节目/票档、数量上限（默认 10）、金额与票档价一致（{@code PRICE_ERROR}）
     * 以及观演人数与票数一致且归属当前用户。
     * <p>
     * 预生成正式订单号随候补入队，暗池撮合时直接复用；候补落库状态 1（待兑现），
     * 默认 30 分钟过期（上限由 {@code ticketflow.waitlist.max-expire-minutes} 控制），
     * 并以微秒时间戳为 score 写入节目/票档维度的 Redis ZSet。
     *
     * @param userId 当前用户 id
     * @param dto    候补参数
     * @return 候补号 waitlistNo
     * @throws TicketFlowFrameException 参数缺失或票数超限（{@code ARGUMENT_EMPTY}）、总价与票档价不符（{@code PRICE_ERROR}）或观演人校验失败
     */
    public Long create(Long userId, WaitlistCreateDto dto) {
        if (dto == null || dto.getProgramId() == null || dto.getTicketCategoryId() == null) {
            throw new TicketFlowFrameException(BaseCode.ARGUMENT_EMPTY);
        }
        int count = dto.getTicketCount() == null || dto.getTicketCount() <= 0 ? 1 : dto.getTicketCount();
        if (count > maxTicketCount) {
            throw new TicketFlowFrameException(BaseCode.ARGUMENT_EMPTY);
        }
        boolean requireContiguous = Boolean.TRUE.equals(dto.getRequireContiguous());
        long waitlistNo = uidGenerator.getOrderNumber(userId);
        // 预生成正式订单号随候补入队，暗池撮合时直接复用
        long preGeneratedOrderNumber = uidGenerator.getOrderNumber(userId);
        long nowMs = System.currentTimeMillis();
        long expireMinutes = dto.getExpireMinutes() == null || dto.getExpireMinutes() <= 0
                ? DEFAULT_EXPIRE_MINUTES : dto.getExpireMinutes();
        if (expireMinutes > maxExpireMinutes) {
            expireMinutes = maxExpireMinutes;
        }
        // 金额以节目服务票档价格为准，不信任客户端传入值
        BigDecimal expectedAmount = resolveExpectedAmount(dto.getProgramId(), dto.getTicketCategoryId(), count);
        if (dto.getTotalAmount() != null && dto.getTotalAmount().compareTo(expectedAmount) != 0) {
            throw new TicketFlowFrameException(BaseCode.PRICE_ERROR);
        }
        List<Long> ticketUserIds = dto.getTicketUserIds();
        if (ticketUserIds != null && !ticketUserIds.isEmpty()) {
            if (ticketUserIds.size() != count) {
                throw new TicketFlowFrameException(BaseCode.ARGUMENT_EMPTY);
            }
            validateTicketUsers(userId, ticketUserIds);
        }
        Date now = new Date(nowMs);
        WaitlistOrder order = new WaitlistOrder();
        order.setId(uidGenerator.getUid());
        order.setWaitlistNo(waitlistNo);
        order.setUserId(userId);
        order.setProgramId(dto.getProgramId());
        order.setTicketCategoryId(dto.getTicketCategoryId());
        order.setTicketCount(count);
        order.setRequireContiguous(requireContiguous ? 1 : 0);
        order.setTicketUserIds(ticketUserIds == null || ticketUserIds.isEmpty()
                ? null : JSON.toJSONString(ticketUserIds));
        order.setTotalAmount(expectedAmount);
        order.setWaitlistStatus(1);
        order.setExpireTime(new Date(nowMs + TimeUnit.MINUTES.toMillis(expireMinutes)));
        order.setCreateTime(now);
        order.setEditTime(now);
        waitlistOrderMapper.insert(order);

        // member 格式：waitlistNo:userId:count:requireContiguous:preGeneratedOrderNumber
        String member = waitlistNo + ":" + userId + ":" + count + ":" + (requireContiguous ? 1 : 0)
                + ":" + preGeneratedOrderNumber;
        RedisKeyBuild zsetKey = zsetKey(dto.getProgramId(), dto.getTicketCategoryId());
        // score 用微秒时间戳，同一毫秒内的候补也能保持入队顺序
        redisCache.executeScript(ZADD_SCRIPT, List.of(zsetKey.getRelKey()),
                String.valueOf(nowMs * 1000L), member);
        BusinessMetrics.increment(meterRegistry, Metrics.WAITLIST_TOTAL,
                Metrics.RESULT, Metrics.RESULT_CREATED);
        return waitlistNo;
    }

    /**
     * 取消候补：校验归属（不存在或非本人抛 {@code ORDER_NOT_EXIST}），仅待兑现（状态 1）可取消。
     * <p>
     * CAS 置状态为 4 成功后从 ZSet 出队；候补已兑现/已过期或并发被改写时返回 false。
     *
     * @param userId 当前用户 id
     * @param dto    取消参数（waitlistNo）
     * @return true 表示本次完成了取消；false 表示状态已非待兑现
     * @throws TicketFlowFrameException 参数缺失（{@code ARGUMENT_EMPTY}）或候补不存在/非本人（{@code ORDER_NOT_EXIST}）
     */
    public boolean cancel(Long userId, WaitlistCancelDto dto) {
        if (dto == null || dto.getWaitlistNo() == null) {
            throw new TicketFlowFrameException(BaseCode.ARGUMENT_EMPTY);
        }
        WaitlistOrder order = waitlistOrderMapper.selectOne(Wrappers.lambdaQuery(WaitlistOrder.class)
                .eq(WaitlistOrder::getWaitlistNo, dto.getWaitlistNo()));
        if (Objects.isNull(order) || !Objects.equals(order.getUserId(), userId)) {
            throw new TicketFlowFrameException(BaseCode.ORDER_NOT_EXIST);
        }
        if (!Objects.equals(order.getWaitlistStatus(), 1)) {
            return false;
        }
        // CAS 只取消仍待兑现的候补，避免覆盖已兑现/已过期终态
        int rows = waitlistOrderMapper.update(null, Wrappers.lambdaUpdate(WaitlistOrder.class)
                .eq(WaitlistOrder::getWaitlistNo, order.getWaitlistNo())
                .eq(WaitlistOrder::getUserId, userId)
                .eq(WaitlistOrder::getWaitlistStatus, 1)
                .set(WaitlistOrder::getWaitlistStatus, 4)
                .set(WaitlistOrder::getEditTime, new Date()));
        if (rows <= 0) {
            // 并发下状态已被兑现/过期任务改写，不再动队列
            return false;
        }
        removeFromQueue(order);
        BusinessMetrics.increment(meterRegistry, Metrics.WAITLIST_TOTAL,
                Metrics.RESULT, Metrics.RESULT_CANCELLED);
        return true;
    }

    /**
     * 当前用户的候补列表，按创建时间倒序。
     *
     * @param userId 当前用户 id
     * @return 候补订单列表
     */
    public List<WaitlistOrder> list(Long userId) {
        return waitlistOrderMapper.selectList(Wrappers.lambdaQuery(WaitlistOrder.class)
                .eq(WaitlistOrder::getUserId, userId)
                .orderByDesc(WaitlistOrder::getCreateTime));
    }

    /**
     * 过期收敛：每轮最多扫描 100 条到期候补，CAS 置状态 3（已过期）成功后从 ZSet 出队。
     * <p>
     * 只有 CAS 成功才出队，避免把并发兑现的记录误移出队列。
     *
     * @return 本轮实际置为过期的条数
     */
    public int expireDueOrders() {
        List<WaitlistOrder> expired = waitlistOrderMapper.selectExpired(new Date(), 100);
        int count = 0;
        for (WaitlistOrder order : expired) {
            // 只有 CAS 置过期成功才出队，避免并发兑现的记录被误移出队列
            int rows = waitlistOrderMapper.update(null, Wrappers.lambdaUpdate(WaitlistOrder.class)
                    .eq(WaitlistOrder::getWaitlistNo, order.getWaitlistNo())
                    .eq(WaitlistOrder::getWaitlistStatus, 1)
                    .set(WaitlistOrder::getWaitlistStatus, 3)
                    .set(WaitlistOrder::getEditTime, new Date()));
            if (rows > 0) {
                removeFromQueue(order);
                count++;
            }
        }
        return count;
    }

    /**
     * 候补队列 ZSet 的 Redis key（{@code WAITLIST_ZSET} + programId + ticketCategoryId）。
     *
     * @param programId        节目 id
     * @param ticketCategoryId 票档 id
     * @return 队列 key
     */
    public RedisKeyBuild zsetKey(Long programId, Long ticketCategoryId) {
        return RedisKeyBuild.createRedisKey(RedisKeyManage.WAITLIST_ZSET, programId, ticketCategoryId);
    }

    private void removeFromQueue(WaitlistOrder order) {
        redisCache.executeScript(ZREM_SCRIPT,
                List.of(zsetKey(order.getProgramId(), order.getTicketCategoryId()).getRelKey()),
                String.valueOf(order.getWaitlistNo()));
    }

    /**
     * 暗池撮合命中后：创建已支付正式订单、出票，并更新候补终态与兑现订单号。
     * <p>
     * 返回已兑现订单（供调用方做 Redis sold 收敛）与未兑现的匹配结果（候补已取消/过期/数据异常，
     * 调用方必须回滚暗池座位归属，避免座位永久锁死）。
     */
    @Transactional(rollbackFor = Exception.class)
    public FulfillOutcome markFulfilled(List<WaitlistMatchResult> matches, Long programId, Long ticketCategoryId) {
        List<FulfilledOrder> fulfilled = new ArrayList<>();
        List<WaitlistMatchResult> unfulfilled = new ArrayList<>();
        if (matches == null || matches.isEmpty()) {
            return new FulfillOutcome(fulfilled, unfulfilled);
        }
        for (WaitlistMatchResult match : matches) {
            if (match.getWaitlistNo() == null || match.getOrderNumber() == null) {
                unfulfilled.add(match);
                continue;
            }
            WaitlistOrder waitlist = waitlistOrderMapper.selectOne(Wrappers.lambdaQuery(WaitlistOrder.class)
                    .eq(WaitlistOrder::getWaitlistNo, match.getWaitlistNo()));
            if (waitlist == null || !Objects.equals(waitlist.getWaitlistStatus(), 1)) {
                if (waitlist != null && Objects.equals(waitlist.getWaitlistStatus(), 2)
                        && Objects.equals(waitlist.getFulfilledOrderNumber(), match.getOrderNumber())) {
                    // 重复回调：候补已兑现为同一订单，不重复建单、不回滚座位，交给调用方幂等收敛
                    FulfilledOrder existing = buildFulfilledFromExisting(waitlist, match, programId, ticketCategoryId);
                    if (existing != null) {
                        fulfilled.add(existing);
                    }
                } else {
                    unfulfilled.add(match);
                }
                continue;
            }
            List<Long> seatIds = match.getSeatIds() == null ? List.of() : match.getSeatIds();
            List<Long> ticketUserIds = parseTicketUserIds(waitlist.getTicketUserIds());
            if (seatIds.isEmpty() || !Objects.equals(seatIds.size(), waitlist.getTicketCount())
                    || (!ticketUserIds.isEmpty() && ticketUserIds.size() != seatIds.size())) {
                unfulfilled.add(match);
                continue;
            }
            // CAS 抢占候补：并发/重试只有一个调用能进入建单
            int rows = waitlistOrderMapper.update(null, Wrappers.lambdaUpdate(WaitlistOrder.class)
                    .eq(WaitlistOrder::getWaitlistNo, match.getWaitlistNo())
                    .eq(WaitlistOrder::getWaitlistStatus, 1)
                    .set(WaitlistOrder::getWaitlistStatus, 2)
                    .set(WaitlistOrder::getFulfilledOrderNumber, match.getOrderNumber())
                    .set(WaitlistOrder::getEditTime, new Date()));
            if (rows <= 0) {
                WaitlistOrder latest = waitlistOrderMapper.selectOne(Wrappers.lambdaQuery(WaitlistOrder.class)
                        .eq(WaitlistOrder::getWaitlistNo, match.getWaitlistNo()));
                if (latest != null && Objects.equals(latest.getWaitlistStatus(), 2)
                        && Objects.equals(latest.getFulfilledOrderNumber(), match.getOrderNumber())) {
                    FulfilledOrder existing = buildFulfilledFromExisting(latest, match, programId, ticketCategoryId);
                    if (existing != null) {
                        fulfilled.add(existing);
                    }
                } else {
                    unfulfilled.add(match);
                }
                continue;
            }
            // 幂等：订单已存在（重复投递/上次建单后状态未推进）
            Order existingOrder = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class)
                    .eq(Order::getOrderNumber, match.getOrderNumber()));
            if (existingOrder != null) {
                FulfilledOrder existing = buildFulfilledFromOrder(existingOrder, match, ticketUserIds, ticketCategoryId);
                if (existing != null) {
                    fulfilled.add(existing);
                }
                continue;
            }
            FulfilledOrder created = createPaidOrder(waitlist, match, programId, ticketCategoryId,
                    seatIds, ticketUserIds);
            fulfilled.add(created);
            registerWaitlistPayBill(created);
            BusinessMetrics.increment(meterRegistry, Metrics.WAITLIST_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_FULFILLED);
        }
        for (int i = 0; i < unfulfilled.size(); i++) {
            BusinessMetrics.increment(meterRegistry, Metrics.WAITLIST_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_UNFULFILLED);
        }
        return new FulfillOutcome(fulfilled, unfulfilled);
    }

    private FulfilledOrder createPaidOrder(WaitlistOrder waitlist, WaitlistMatchResult match,
                                           Long programId, Long ticketCategoryId,
                                           List<Long> seatIds, List<Long> ticketUserIds) {
        Date now = new Date();
        Long identifierId = uidGenerator.getUid();
        Order order = new Order();
        order.setId(uidGenerator.getUid());
        order.setOrderNumber(match.getOrderNumber());
        order.setIdentifierId(identifierId);
        order.setProgramId(programId);
        order.setUserId(waitlist.getUserId());
        order.setProgramPermitChooseSeat(1);
        order.setDistributionMode("电子票");
        order.setTakeTicketMode("请使用购票人身份证直接入场");
        order.setOrderPrice(waitlist.getTotalAmount());
        order.setOrderStatus(OrderStatus.PAY.getCode());
        order.setOrderVersion(OrderVersion.V2_VERSION.getValue());
        order.setCreateOrderTime(now);
        order.setPayOrderTime(now);
        orderMapper.insert(order);

        List<OrderTicketUser> ticketUsers = new ArrayList<>();
        List<SeatIdAndTicketUserIdDomain> seatUserPairs = new ArrayList<>();
        for (int i = 0; i < seatIds.size(); i++) {
            Long ticketUserId = i < ticketUserIds.size() ? ticketUserIds.get(i) : 0L;
            OrderTicketUser ticketUser = new OrderTicketUser();
            ticketUser.setId(uidGenerator.getUid());
            ticketUser.setOrderNumber(match.getOrderNumber());
            ticketUser.setProgramId(programId);
            ticketUser.setUserId(waitlist.getUserId());
            ticketUser.setTicketUserId(ticketUserId);
            ticketUser.setSeatId(seatIds.get(i));
            ticketUser.setTicketCategoryId(ticketCategoryId);
            ticketUser.setOrderPrice(waitlist.getTotalAmount());
            ticketUser.setPayOrderPrice(waitlist.getTotalAmount());
            ticketUser.setOrderStatus(OrderStatus.PAY.getCode());
            ticketUser.setCreateOrderTime(now);
            ticketUser.setPayOrderTime(now);
            orderTicketUserMapper.insert(ticketUser);
            ticketUsers.add(ticketUser);
            seatUserPairs.add(new SeatIdAndTicketUserIdDomain(seatIds.get(i), ticketUserId));
        }
        ticketService.issueForPaidOrder(order, ticketUsers);

        // outbox 与订单同事务登记：节目服务 DB 座位/余票收敛由 ProgramSyncService 兜底重试
        Map<Long, List<Long>> seatMap = new HashMap<>(1);
        seatMap.put(ticketCategoryId, new ArrayList<>(seatIds));
        ProgramSyncPayload payload = ProgramSyncPayload.of(
                programId, match.getOrderNumber(), waitlist.getUserId(), identifierId,
                SellStatus.SOLD.getCode(), OrderVersion.V2_VERSION.getValue(), seatMap);
        payload.setOrderStatus(OrderStatus.PAY.getCode());
        programSyncMapper.enqueue(match.getOrderNumber(), DateUtils.now(), JSON.toJSONString(payload));

        return new FulfilledOrder(match.getOrderNumber(), waitlist.getUserId(), identifierId,
                programId, waitlist.getTotalAmount(), seatMap, seatUserPairs);
    }

    private FulfilledOrder buildFulfilledFromExisting(WaitlistOrder waitlist, WaitlistMatchResult match,
                                                      Long programId, Long ticketCategoryId) {
        Order order = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class)
                .eq(Order::getOrderNumber, match.getOrderNumber()));
        if (order == null) {
            log.warn("候补已标记兑现但订单不存在 orderNumber : {} waitlistNo : {}",
                    match.getOrderNumber(), match.getWaitlistNo());
            return null;
        }
        return buildFulfilledFromOrder(order, match, parseTicketUserIds(waitlist.getTicketUserIds()),
                ticketCategoryId);
    }

    private FulfilledOrder buildFulfilledFromOrder(Order order, WaitlistMatchResult match,
                                                   List<Long> ticketUserIds, Long ticketCategoryId) {
        List<Long> seatIds = match.getSeatIds() == null ? List.of() : match.getSeatIds();
        if (seatIds.isEmpty()) {
            return null;
        }
        Map<Long, List<Long>> seatMap = new HashMap<>(1);
        seatMap.put(ticketCategoryId, new ArrayList<>(seatIds));
        List<SeatIdAndTicketUserIdDomain> seatUserPairs = new ArrayList<>(seatIds.size());
        for (int i = 0; i < seatIds.size(); i++) {
            Long ticketUserId = i < ticketUserIds.size() ? ticketUserIds.get(i) : 0L;
            seatUserPairs.add(new SeatIdAndTicketUserIdDomain(seatIds.get(i), ticketUserId));
        }
        return new FulfilledOrder(order.getOrderNumber(), order.getUserId(), order.getIdentifierId(),
                order.getProgramId(), order.getOrderPrice(), seatMap, seatUserPairs);
    }

    /** 账单登记是附加留痕：移到事务提交后执行，失败不回滚已出票的正式订单，只告警 */
    private void registerWaitlistPayBill(FulfilledOrder fulfilled) {
        WaitlistPayBillDto payBillDto = new WaitlistPayBillDto();
        payBillDto.setOrderNumber(String.valueOf(fulfilled.orderNumber()));
        payBillDto.setAmount(fulfilled.totalAmount());
        payBillDto.setSubject("候补订单兑现");
        Runnable task = () -> {
            try {
                payClient.recordWaitlistPaidBill(payBillDto);
            } catch (Exception e) {
                log.warn("候补兑现登记支付账单失败 orderNumber : {}", fulfilled.orderNumber(), e);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }

    private BigDecimal resolveExpectedAmount(Long programId, Long ticketCategoryId, int count) {
        TicketCategoryListDto query = new TicketCategoryListDto();
        query.setProgramId(programId);
        query.setTicketCategoryIdList(List.of(ticketCategoryId));
        ApiResponse<List<TicketCategoryDetailVo>> response;
        try {
            response = programClient.selectList(query);
        } catch (Exception e) {
            log.error("候补创建查询票档价格失败 programId : {} ticketCategoryId : {}", programId, ticketCategoryId, e);
            throw new TicketFlowFrameException(BaseCode.SYSTEM_ERROR);
        }
        if (response == null || !Objects.equals(response.getCode(), BaseCode.SUCCESS.getCode())
                || response.getData() == null) {
            throw new TicketFlowFrameException(BaseCode.TICKET_CATEGORY_NOT_EXIST);
        }
        BigDecimal price = response.getData().stream()
                .filter(vo -> Objects.equals(vo.getId(), ticketCategoryId))
                .map(TicketCategoryDetailVo::getPrice)
                .filter(Objects::nonNull)
                .findFirst()
                .orElseThrow(() -> new TicketFlowFrameException(BaseCode.TICKET_CATEGORY_NOT_EXIST));
        return price.multiply(BigDecimal.valueOf(count));
    }

    private void validateTicketUsers(Long userId, List<Long> ticketUserIds) {
        TicketUserListDto query = new TicketUserListDto();
        query.setUserId(userId);
        ApiResponse<List<TicketUserVo>> response;
        try {
            response = userClient.list(query);
        } catch (Exception e) {
            log.error("候补创建校验购票人失败 userId : {}", userId, e);
            throw new TicketFlowFrameException(BaseCode.SYSTEM_ERROR);
        }
        if (response == null || !Objects.equals(response.getCode(), BaseCode.SUCCESS.getCode())
                || response.getData() == null) {
            throw new TicketFlowFrameException(BaseCode.TICKET_USER_EMPTY);
        }
        Set<Long> owned = response.getData().stream()
                .map(TicketUserVo::getId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Set<Long> seen = new HashSet<>();
        for (Long ticketUserId : ticketUserIds) {
            if (ticketUserId == null || !owned.contains(ticketUserId) || !seen.add(ticketUserId)) {
                throw new TicketFlowFrameException(BaseCode.TICKET_USER_EMPTY);
            }
        }
    }

    private List<Long> parseTicketUserIds(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<Long> ids = JSON.parseArray(json, Long.class);
            return ids == null ? List.of() : ids;
        } catch (Exception e) {
            return List.of();
        }
    }

    private static RedisScript<Long> createLongScript(String path) {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource(path));
        script.setResultType(Long.class);
        return script;
    }

    /** 候补兑现结果：fulfilled 需要调用方做 Redis sold 收敛；unfulfilled 需要回滚暗池座位归属 */
    public record FulfillOutcome(List<FulfilledOrder> fulfilled, List<WaitlistMatchResult> unfulfilled) {
        public FulfillOutcome {
            fulfilled = List.copyOf(fulfilled);
            unfulfilled = List.copyOf(unfulfilled);
        }
    }

    /** 已兑现订单的收敛参数 */
    public record FulfilledOrder(Long orderNumber, Long userId, Long identifierId, Long programId,
                                 BigDecimal totalAmount, Map<Long, List<Long>> seatMap,
                                 List<SeatIdAndTicketUserIdDomain> seatIdAndTicketUserIdList) {
        public FulfilledOrder {
            Map<Long, List<Long>> seatMapCopy = new HashMap<>();
            if (seatMap != null) {
                seatMap.forEach((key, value) -> seatMapCopy.put(key, List.copyOf(value)));
            }
            seatMap = Map.copyOf(seatMapCopy);
            seatIdAndTicketUserIdList = List.copyOf(seatIdAndTicketUserIdList);
        }
    }
}
