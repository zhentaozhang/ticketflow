package com.ticketflow.order.service.payment;

import com.ticketflow.order.service.order.OrderProgramCacheReverseService;
import com.ticketflow.order.service.order.OrderProgramSyncService;
import com.ticketflow.order.service.ticket.TicketService;

import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.order.entity.Order;
import com.ticketflow.order.entity.OrderTicketUser;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.order.service.enums.ReconciliationStatus;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.order.mapper.OrderProgramSyncMapper;
import com.ticketflow.order.mapper.OrderTicketUserMapper;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.order.service.domain.ProgramSyncPayload;
import com.ticketflow.order.service.domain.SeatIdAndTicketUserIdDomain;
import com.ticketflow.order.service.statemachine.OrderStateMachine;
import com.ticketflow.util.DateUtils;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 已支付订单退款的本地收尾。
 * <p>
 * 单独成 bean 的原因与 {@link OrderRefundSettleService} 相同：{@code @Transactional} 必须经过代理，
 * 在调用方同类里直接调用等于没有事务。收尾要同时完成：
 * 订单 REFUNDING→REFUND、购票人子表同步、退款时间、对账标记、座位回补 outbox。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaidRefundSettleService {

    private final OrderMapper orderMapper;
    private final OrderTicketUserMapper orderTicketUserMapper;
    private final OrderProgramCacheReverseService orderProgramCacheReverseService;
    private final OrderProgramSyncMapper orderProgramSyncMapper;
    private final OrderProgramSyncService orderProgramSyncService;
    private final TicketService ticketService;
    private final OrderStateMachine orderStateMachine;
    private final MeterRegistry meterRegistry;

    /**
     * @return true = 本地已是已退单（本次成功或此前已完成）
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean settlePaidRefund(Order order) {
        // 状态机是"非法迁移"的唯一答案来源：这里先断言再 CAS。
        // 必须先断言，不能只靠 SQL 的 eq(order_status=REFUNDING) 兜底——
        // 否则状态机表里 REFUNDING→REFUND 的边形同虚设，加新边不会生效、改错也不会失败。
        orderStateMachine.assertTransitOrSame(order.getOrderStatus(), OrderStatus.REFUND.getCode());
        Date now = DateUtils.now();
        int rows = orderMapper.update(null, Wrappers.lambdaUpdate(Order.class)
                .eq(Order::getOrderNumber, order.getOrderNumber())
                .eq(Order::getOrderStatus, OrderStatus.REFUNDING.getCode())
                .set(Order::getOrderStatus, OrderStatus.REFUND.getCode())
                .set(Order::getRefundOrderTime, now)
                .set(Order::getPayReconciliationStatus, ReconciliationStatus.RECONCILIATION_FINISH.getCode())
                .set(Order::getEditTime, now));
        if (rows <= 0) {
            Order latest = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class)
                    .eq(Order::getOrderNumber, order.getOrderNumber()));
            return Objects.nonNull(latest) && Objects.equals(latest.getOrderStatus(), OrderStatus.REFUND.getCode());
        }
        orderTicketUserMapper.update(null, Wrappers.lambdaUpdate(OrderTicketUser.class)
                .eq(OrderTicketUser::getOrderNumber, order.getOrderNumber())
                .in(OrderTicketUser::getOrderStatus,
                        OrderStatus.PAY.getCode(), OrderStatus.REFUNDING.getCode())
                .set(OrderTicketUser::getOrderStatus, OrderStatus.REFUND.getCode())
                .set(OrderTicketUser::getEditTime, now));
        // 退款成功即票面失效：与订单/购票人子表在同一事务内作废，
        // 否则用户拿原二维码仍能通过验签并在闸机核销成功（核销侧另有订单状态兜底）。
        ticketService.voidTicketsByOrderNumbers(List.of(order.getOrderNumber()));

        List<OrderTicketUser> ticketUsers = orderTicketUserMapper.selectList(
                Wrappers.lambdaQuery(OrderTicketUser.class)
                        .eq(OrderTicketUser::getOrderNumber, order.getOrderNumber()));
        Map<Long, List<Long>> seatMap = ticketUsers.stream().collect(Collectors.groupingBy(
                OrderTicketUser::getTicketCategoryId,
                Collectors.mapping(OrderTicketUser::getSeatId, Collectors.toList())));
        List<SeatIdAndTicketUserIdDomain> seatUserList = ticketUsers.stream()
                .map(t -> new SeatIdAndTicketUserIdDomain(t.getSeatId(), t.getTicketUserId()))
                .toList();

        ProgramSyncPayload payload = ProgramSyncPayload.of(
                order.getProgramId(), order.getOrderNumber(), order.getUserId(), order.getIdentifierId(),
                SellStatus.NO_SOLD.getCode(), order.getOrderVersion(), seatMap);
        // 退款与未支付取消的 sellStatus 都是 NO_SOLD，但 Redis 源状态不同：
        // 退款前座位已售（sold_bm=1），未支付取消时座位仍归本单锁定（owner 指向本单），
        // 反向 Lua 需要靠 orderStatus 区分迁移路径。
        payload.setOrderStatus(OrderStatus.REFUND.getCode());
        String payloadJson = JSON.toJSONString(payload);
        orderProgramSyncMapper.enqueue(order.getOrderNumber(), now, payloadJson);

        Runnable afterCommit = () -> {
            try {
                orderProgramCacheReverseService.safeRollbackAccountOrderCount(
                        order.getUserId(), order.getProgramId(), ticketUsers.size());
                orderProgramCacheReverseService.syncProgramCache(
                        order.getProgramId(), order.getOrderNumber(), seatMap, OrderStatus.REFUND,
                        order.getIdentifierId(),
                        order.getUserId(), seatUserList);
                orderProgramSyncService.flushAfterCommit(payload);
            } catch (Exception e) {
                log.error("退票后座位/限购收敛失败，交由 outbox 与对账重试 orderNumber : {}",
                        order.getOrderNumber(), e);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    afterCommit.run();
                }
            });
        } else {
            afterCommit.run();
        }
        BusinessMetrics.increment(meterRegistry, Metrics.ORDER_REFUND_SETTLE_TOTAL,
                Metrics.RESULT, Metrics.RESULT_SUCCESS);
        log.info("退票完成：订单置已退单 orderNumber : {}", order.getOrderNumber());
        return true;
    }
}
