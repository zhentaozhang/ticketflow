package com.ticketflow.order.service.order;

import com.ticketflow.order.service.ticket.TicketService;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.collection.CollectionUtil;
import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.contract.domain.OrderCreateMq;
import com.ticketflow.order.dto.OrderCancelDto;
import com.ticketflow.order.entity.Order;
import com.ticketflow.order.entity.OrderTicketUser;
import com.ticketflow.order.entity.OrderTicketUserRecord;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.RecordType;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.order.mapper.ProgramSyncMapper;
import com.ticketflow.order.mapper.OrderTicketUserMapper;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.redisson.repeatlimit.annotation.RepeatLimit;
import com.ticketflow.redisson.lock.annotation.ServiceLock;
import com.ticketflow.order.domain.ProgramSyncPayload;
import com.ticketflow.order.domain.SeatIdAndTicketUserIdDomain;
import com.ticketflow.order.service.statemachine.StateMachine;
import com.ticketflow.idgenerator.UidGenerator;
import com.ticketflow.util.DateUtils;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import static com.ticketflow.constant.DistributedLockConstants.UPDATE_ORDER_STATUS_LOCK;
import static com.ticketflow.constant.RepeatLimitBizNames.CANCEL_PROGRAM_ORDER;

/**
 * 订单状态机与本地事务边界。
 * <p>
 * 只负责 PAY/CANCEL 两种状态迁移、票务明细/流水/outbox 的同事务写入，以及事务提交后的
 * Redis、Feign、出票动作。支付与取消入口仍保留各自的分布式锁和重复执行限制。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderLifecycleService {

    private final UidGenerator uidGenerator;
    private final OrderMapper orderMapper;
    private final OrderTicketUserMapper orderTicketUserMapper;
    private final TicketUserRecordService ticketUserRecordService;
    private final ProgramCacheReverseService programCacheReverseService;
    private final ProgramSyncMapper programSyncMapper;
    private final ProgramSyncService programSyncService;
    private final TicketService ticketService;
    private final RedisCache redisCache;
    private final OrderQueryService orderQueryService;
    private final StateMachine stateMachine;
    private final AfterCommitDispatcher afterCommitDispatcher;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MeterRegistry meterRegistry;

    /**
     * 订单取消（幂等入口）。
     */
    @RepeatLimit(name = CANCEL_PROGRAM_ORDER, keys = {"#orderCancelDto.orderNumber"})
    @ServiceLock(name = UPDATE_ORDER_STATUS_LOCK, keys = {"#orderCancelDto.orderNumber"})
    @Transactional(rollbackFor = Exception.class)
    public boolean cancel(OrderCancelDto orderCancelDto) {
        updateOrderRelatedData(orderCancelDto.getOrderNumber(), OrderStatus.CANCEL);
        return true;
    }

    /**
     * HTTP 取消入口：内部自动关单没有登录身份，因此归属校验只放在这里。
     * @throws TicketFlowFrameException 订单不存在（{@code ORDER_NOT_EXIST}）、非未支付（{@code CAN_NOT_CANCEL}）或状态迁移被拒绝
     */
    @RepeatLimit(name = CANCEL_PROGRAM_ORDER, keys = {"#orderCancelDto.orderNumber"})
    @ServiceLock(name = UPDATE_ORDER_STATUS_LOCK, keys = {"#orderCancelDto.orderNumber"})
    @Transactional(rollbackFor = Exception.class)
    public boolean initiateCancel(OrderCancelDto orderCancelDto) {
        Order order = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class)
                .eq(Order::getOrderNumber, orderCancelDto.getOrderNumber()));
        if (Objects.isNull(order)) {
            throw new TicketFlowFrameException(BaseCode.ORDER_NOT_EXIST);
        }
        orderQueryService.assertOrderOwnership(order);
        if (!Objects.equals(order.getOrderStatus(), OrderStatus.NO_PAY.getCode())) {
            throw new TicketFlowFrameException(BaseCode.CAN_NOT_CANCEL);
        }
        return cancel(orderCancelDto);
    }

    // 事务内只处理本地 DB 写；事务提交后再执行 Redis、Lua、Feign 等非事务操作。
    /**
     * 状态迁移核心（仅允许 PAY / CANCEL）：校验订单存在与状态机合法 → 条件 CAS 更新主订单与购票人
     * （失败抛状态冲突）→ 同事务写流水与节目同步 outbox → 事务提交后收敛 Redis、
     * 异步推送节目数据并在支付时出票（失败由对账/补票任务兜底）。
     *
     * @param orderNumber 订单号
     * @param orderStatus 目标状态，仅支持 PAY 与 CANCEL
     * @throws TicketFlowFrameException 目标状态非法、订单不存在或当前状态不允许迁移
     */
    @Transactional(rollbackFor = Exception.class)
    public void updateOrderRelatedData(Long orderNumber, OrderStatus orderStatus) {
        if (!(Objects.equals(orderStatus.getCode(), OrderStatus.CANCEL.getCode())
                || Objects.equals(orderStatus.getCode(), OrderStatus.PAY.getCode()))) {
            throw new TicketFlowFrameException(BaseCode.OPERATE_ORDER_STATUS_NOT_PERMIT);
        }

        Order order = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class)
                .eq(Order::getOrderNumber, orderNumber));
        checkOrderStatus(order);
        stateMachine.assertTransit(order.getOrderStatus(), orderStatus.getCode());
        Integer expectStatus = order.getOrderStatus();

        List<OrderTicketUser> orderTicketUserList = orderTicketUserMapper.selectList(
                Wrappers.lambdaQuery(OrderTicketUser.class)
                        .eq(OrderTicketUser::getOrderNumber, order.getOrderNumber()));
        if (CollectionUtil.isEmpty(orderTicketUserList)) {
            throw new TicketFlowFrameException(BaseCode.TICKET_USER_ORDER_NOT_EXIST);
        }

        Order updateOrder = new Order();
        updateOrder.setId(order.getId());
        updateOrder.setOrderStatus(orderStatus.getCode());
        OrderTicketUser updateOrderTicketUser = new OrderTicketUser();
        updateOrderTicketUser.setOrderStatus(orderStatus.getCode());

        // 只决定码值。字符串形式（reduce/changeStatus/increase）不落库——
        // 它只在需要拼 Redis key 的地方由 RecordType.getValueByCode(code) 派生，
        // 避免"同一概念两处存储、手写漂移"的问题。
        Integer recordTypeCode = RecordType.CHANGE_STATUS.getCode();
        if (Objects.equals(orderStatus.getCode(), OrderStatus.PAY.getCode())) {
            updateOrder.setPayOrderTime(DateUtils.now());
            updateOrderTicketUser.setPayOrderTime(DateUtils.now());
        } else if (Objects.equals(orderStatus.getCode(), OrderStatus.CANCEL.getCode())) {
            updateOrder.setCancelOrderTime(DateUtils.now());
            updateOrderTicketUser.setCancelOrderTime(DateUtils.now());
            recordTypeCode = RecordType.INCREASE.getCode();
        }

        // 主订单条件更新是最终裁决：锁失效时也只有一个状态迁移能成功。
        int updateOrderResult = orderMapper.update(updateOrder,
                Wrappers.lambdaUpdate(Order.class)
                        .eq(Order::getOrderNumber, order.getOrderNumber())
                        .eq(Order::getOrderStatus, expectStatus));
        int updateTicketUserOrderResult = orderTicketUserMapper.update(updateOrderTicketUser,
                Wrappers.lambdaUpdate(OrderTicketUser.class)
                        .eq(OrderTicketUser::getOrderNumber, order.getOrderNumber()));
        if (updateOrderResult <= 0) {
            throw new TicketFlowFrameException(BaseCode.ORDER_STATUS_CHANGED);
        }
        if (updateTicketUserOrderResult <= 0) {
            throw new TicketFlowFrameException(BaseCode.ORDER_CANCEL_ERROR);
        }
        if (Objects.equals(orderStatus.getCode(), OrderStatus.PAY.getCode())) {
            BusinessMetrics.increment(meterRegistry, Metrics.PAY_SUCCESS_TOTAL);
        }

        List<SeatIdAndTicketUserIdDomain> seatIdAndTicketUserIdDomainList = new ArrayList<>();
        List<OrderTicketUserRecord> orderTicketUserRecordList = new ArrayList<>();
        for (OrderTicketUser orderTicketUser : orderTicketUserList) {
            OrderTicketUserRecord orderTicketUserRecord = new OrderTicketUserRecord();
            BeanUtil.copyProperties(orderTicketUser, orderTicketUserRecord);
            orderTicketUserRecord.setId(uidGenerator.getUid());
            orderTicketUserRecord.setIdentifierId(order.getIdentifierId());
            orderTicketUserRecord.setTicketUserOrderId(orderTicketUser.getId());
            orderTicketUserRecord.setRecordTypeCode(recordTypeCode);
            orderTicketUserRecordList.add(orderTicketUserRecord);
            seatIdAndTicketUserIdDomainList.add(new SeatIdAndTicketUserIdDomain(
                    orderTicketUser.getSeatId(), orderTicketUser.getTicketUserId()));
        }
        ticketUserRecordService.saveBatch(orderTicketUserRecordList);

        Long programId = order.getProgramId();
        Map<Long, List<OrderTicketUser>> orderTicketUserSeatList = orderTicketUserList.stream()
                .collect(Collectors.groupingBy(OrderTicketUser::getTicketCategoryId));
        Map<Long, List<Long>> seatMap = new HashMap<>(orderTicketUserSeatList.size());
        orderTicketUserSeatList.forEach((key, value) -> seatMap.put(key,
                value.stream().map(OrderTicketUser::getSeatId).collect(Collectors.toList())));

        // outbox 与状态 CAS 同事务登记，事务提交后再调用 Feign。
        final ProgramSyncPayload programSyncPayload;
        boolean syncProgramData = Objects.equals(orderStatus.getCode(), OrderStatus.PAY.getCode())
                || Objects.equals(orderStatus.getCode(), OrderStatus.CANCEL.getCode());
        if (syncProgramData) {
            programSyncPayload = ProgramSyncPayload.of(
                    programId,
                    order.getOrderNumber(),
                    order.getUserId(),
                    order.getIdentifierId(),
                    Objects.equals(orderStatus.getCode(), OrderStatus.PAY.getCode())
                            ? SellStatus.SOLD.getCode() : SellStatus.NO_SOLD.getCode(),
                    order.getOrderVersion(),
                    seatMap);
            programSyncPayload.setOrderStatus(orderStatus.getCode());
            String payloadJson = JSON.toJSONString(programSyncPayload);
            Date syncTime = DateUtils.now();
            programSyncMapper.enqueue(order.getOrderNumber(), syncTime, payloadJson);
        } else {
            programSyncPayload = null;
        }

        Runnable afterCommitWork = () -> {
            try {
                if (Objects.equals(orderStatus.getCode(), OrderStatus.CANCEL.getCode())) {
                    programCacheReverseService.safeRollbackAccountOrderCount(
                            order.getUserId(), order.getProgramId(), updateTicketUserOrderResult);
                }
                // Redis 位图座位/余票回迁保持同步：它是一次 Lua 调用，无网络、无重试兜底，
                // 异步化只会把"静默失败"的概率放大，收益为零。
                programCacheReverseService.convergeProgramCache(
                        programId,
                        orderNumber,
                        seatMap,
                        orderStatus,
                        order.getIdentifierId(),
                        order.getUserId(),
                        seatIdAndTicketUserIdDomainList);
            } catch (Exception e) {
                log.error("支付/取消后 Redis 收敛失败 订单号 : {} 状态 : {}",
                        orderNumber, orderStatus, e);
            }
            // 远程/重活部分全部挪出提交线程：
            // - flushAfterCommit 是 Feign 调用（program-service 回写），失败由 outbox 重试兜底；
            // - 出票是本地 DB 写，失败由 TicketIssueReconcileTask（每 5 分钟）兜底。
            // 放在提交线程里会让「支付宝回调」这类入口的响应时间被下游抖动直接拖长。
            dispatchAfterCommitRemoteWork(order, orderStatus, orderNumber, orderTicketUserList,
                    programSyncPayload);
        };

        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    afterCommitWork.run();
                }
            });
        } else {
            afterCommitWork.run();
        }
    }

    /**
     * 提交后的远程/重活派发。
     * <p>
     * 两段工作分开派发，因为它们的失败后果不同：
     * <ul>
     *   <li><b>节目数据推送</b>走 guaranteed：outbox 记录已经在同一事务里写下了，
     *       这里只是"尽早推一次"。池满时退回调用线程同步执行——宁可这次回调慢一点，
     *       也要把它推进（不然要等一整轮定时任务）；</li>
     *   <li><b>出票</b>走 best-effort：漏了由 {@code TicketIssueReconcileTask}（每 5 分钟）
     *       按「票数 < 购票人数」补齐。池满时直接丢弃并计数，绝不在回调线程上跑 DB 写——
     *       积压时刻恰好是尖峰时刻，在 Tomcat 回调线程上做出票正是要避免的事。</li>
     * </ul>
     * 两者不能共用一个 {@code dispatch}（池满即同步）：那等于把最重的那段又搬回回调线程。
     */
    private void dispatchAfterCommitRemoteWork(Order order, OrderStatus orderStatus, Long orderNumber,
                                               List<OrderTicketUser> orderTicketUserList,
                                               ProgramSyncPayload programSyncPayload) {
        if (Objects.nonNull(programSyncPayload)) {
            afterCommitDispatcher.dispatchGuaranteed(() -> {
                try {
                    programSyncService.flushAfterCommit(programSyncPayload);
                } catch (Exception e) {
                    log.error("支付/取消后远程同步失败，等待 outbox 重试 订单号 : {} 状态 : {}",
                            orderNumber, orderStatus, e);
                }
            });
        }
        if (Objects.equals(orderStatus.getCode(), OrderStatus.PAY.getCode())) {
            afterCommitDispatcher.dispatchBestEffort(() -> {
                try {
                    ticketService.issueForPaidOrder(order, orderTicketUserList);
                } catch (Exception e) {
                    log.error("支付成功后出票失败，等待补票任务兜底 orderNumber : {}", orderNumber, e);
                }
            });
        }
    }

    /**
     * 校验订单存在且不处于终态：已取消/已支付/已退单/退款中分别抛对应业务码。
     *
     * @param order 待校验订单，null 抛订单不存在
     * @throws TicketFlowFrameException 订单不存在/已取消/已支付/已退单/退款中（{@code ORDER_NOT_EXIST}、{@code ORDER_CANCEL}、{@code ORDER_PAY}、{@code ORDER_REFUND}、{@code ORDER_REFUNDING}）
     */
    public void checkOrderStatus(Order order) {
        if (Objects.isNull(order)) {
            throw new TicketFlowFrameException(BaseCode.ORDER_NOT_EXIST);
        }
        if (Objects.equals(order.getOrderStatus(), OrderStatus.CANCEL.getCode())) {
            throw new TicketFlowFrameException(BaseCode.ORDER_CANCEL);
        }
        if (Objects.equals(order.getOrderStatus(), OrderStatus.PAY.getCode())) {
            throw new TicketFlowFrameException(BaseCode.ORDER_PAY);
        }
        if (Objects.equals(order.getOrderStatus(), OrderStatus.REFUND.getCode())) {
            throw new TicketFlowFrameException(BaseCode.ORDER_REFUND);
        }
        if (Objects.equals(order.getOrderStatus(), OrderStatus.REFUNDING.getCode())) {
            throw new TicketFlowFrameException(BaseCode.ORDER_REFUNDING);
        }
    }

    /**
     * 消费者放弃建单消息后清理 PENDING 记录。
     */
    public void removePendingOrder(OrderCreateMq orderCreateMq) {
        try {
            redisCache.removeForList(RedisKeyBuild.createRedisKey(
                    RedisKeyManage.ORDER_CREATE_PENDING, orderCreateMq.getProgramId()),
                    new com.ticketflow.contract.domain.PendingOrder(orderCreateMq), 1);
        } catch (Exception e) {
            log.warn("移除 PENDING 记录失败 orderNumber : {}", orderCreateMq.getOrderNumber(), e);
        }
    }
}
