package com.ticketflow.order.schedule;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import io.micrometer.core.instrument.MeterRegistry;
import com.ticketflow.constant.OrderCancelConstant;
import com.ticketflow.contract.client.PayClient;
import com.ticketflow.order.dto.OrderCancelDto;
import com.ticketflow.order.entity.Order;
import com.ticketflow.api.ApiResponse;
import com.ticketflow.contract.dto.TradeCheckDto;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.PayBillStatus;
import com.ticketflow.enums.PayChannel;
import com.ticketflow.contract.vo.TradeCheckVo;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.order.service.order.OrderService;
import com.ticketflow.redisson.lock.LockType;
import com.ticketflow.redisson.util.ServiceLockTool;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 未支付订单关单任务测试：渠道已支付时收敛而非取消、查单失败保守处理、单笔失败不阻断后续订单。
 */
class UnpaidOrderCancelTaskTest {

    private OrderService orderService;
    private OrderMapper orderMapper;
    private PayClient payClient;
    private ServiceLockTool serviceLockTool;
    private RLock lock;
    private UnpaidOrderCancelTask task;

    private static final Long ORDER_NUMBER_1 = 1001L;
    private static final Long ORDER_NUMBER_2 = 1002L;

    @BeforeEach
    void setUp() throws Exception {
        orderService = mock(OrderService.class);
        orderMapper = mock(OrderMapper.class);
        serviceLockTool = mock(ServiceLockTool.class);
        lock = mock(RLock.class);

        when(serviceLockTool.getLock(eq(LockType.Reentrant), any(), any())).thenReturn(lock);
        when(lock.tryLock(eq(0L), eq(TimeUnit.SECONDS))).thenReturn(true);

        payClient = mock(PayClient.class);
        task = new UnpaidOrderCancelTask(orderService, orderMapper, payClient, serviceLockTool,
                mock(MeterRegistry.class));
    }

    @Test
    void runCancelTask_success() throws Exception {
        Order order1 = new Order();
        order1.setOrderNumber(ORDER_NUMBER_1);
        order1.setOrderStatus(OrderStatus.NO_PAY.getCode());

        Order order2 = new Order();
        order2.setOrderNumber(ORDER_NUMBER_2);
        order2.setOrderStatus(OrderStatus.NO_PAY.getCode());

        when(orderMapper.selectList(any(Wrapper.class))).thenReturn(List.of(order1, order2));
        when(orderService.cancel(any(OrderCancelDto.class))).thenReturn(true);

        task.runCancelTask();

        verify(orderService, timeout(2000)).cancel(org.mockito.Mockito.argThat(dto -> dto.getOrderNumber().equals(ORDER_NUMBER_1)));
        verify(orderService, timeout(2000)).cancel(org.mockito.Mockito.argThat(dto -> dto.getOrderNumber().equals(ORDER_NUMBER_2)));
        verify(lock, timeout(2000)).unlock();
    }

    @Test
    void runCancelTask_empty_returnsEarly() throws Exception {
        when(orderMapper.selectList(any(Wrapper.class))).thenReturn(Collections.emptyList());

        task.runCancelTask();

        verify(orderService, never()).cancel(any(OrderCancelDto.class));
        verify(lock, timeout(2000)).unlock();
    }

    @Test
    void runCancelTask_lockFailed_skips() throws Exception {
        when(lock.tryLock(eq(0L), eq(TimeUnit.SECONDS))).thenReturn(false);

        task.runCancelTask();

        verify(orderMapper, never()).selectList(any());
        verify(lock, never()).unlock();
    }

    @Test
    void timeoutWindow_isDerivedFromSharedConstantAndLaterThanNormalPath() {
        int expectedWindow = (int) (OrderCancelConstant.DELAY_ORDER_CANCEL_TIME_UNIT
                .toMinutes(OrderCancelConstant.DELAY_ORDER_CANCEL_TIME)
                + OrderCancelConstant.ORDER_CANCEL_FALLBACK_TOLERANCE_MINUTES);

        assertEquals(expectedWindow, task.timeoutMinutes(),
                "兜底窗口必须由 OrderCancelConstant 派生，不得硬编码为第二套超时口径");
        assertTrue(expectedWindow > OrderCancelConstant.DELAY_ORDER_CANCEL_TIME,
                "兜底窗口必须晚于延迟队列的正常关单时长，否则会与延迟队列重复关单");
    }

    @Test
    void runCancelTask_singleFailureDoesNotBlockSubsequentOrders() throws Exception {
        Order order1 = new Order();
        order1.setOrderNumber(ORDER_NUMBER_1);

        Order order2 = new Order();
        order2.setOrderNumber(ORDER_NUMBER_2);

        when(orderMapper.selectList(any(Wrapper.class))).thenReturn(List.of(order1, order2));
        when(orderService.cancel(org.mockito.Mockito.argThat(dto -> dto != null && java.util.Objects.equals(dto.getOrderNumber(), ORDER_NUMBER_1))))
                .thenThrow(new RuntimeException("Simulated cancel error"));
        when(orderService.cancel(org.mockito.Mockito.argThat(dto -> dto != null && java.util.Objects.equals(dto.getOrderNumber(), ORDER_NUMBER_2))))
                .thenReturn(true);

        task.processTimeoutOrders();

        verify(orderService).cancel(org.mockito.Mockito.argThat(dto -> dto != null && java.util.Objects.equals(dto.getOrderNumber(), ORDER_NUMBER_1)));
        verify(orderService).cancel(org.mockito.Mockito.argThat(dto -> dto != null && java.util.Objects.equals(dto.getOrderNumber(), ORDER_NUMBER_2)));
    }

    /**
     * 回调丢失时渠道可能早已收款。这里既不能关单，也不能只记日志：
     * 前端轮询是唯一会补状态的入口，用户付款后关浏览器就没人再调它。
     */
    @Test
    void runCancelTask_channelPaid_convergesOrderWithoutCancelling() throws Exception {
        Order order = new Order();
        order.setOrderNumber(ORDER_NUMBER_1);
        order.setOrderStatus(OrderStatus.NO_PAY.getCode());
        order.setPayOrderType(PayChannel.ALIPAY.getCode());

        when(orderMapper.selectList(any(Wrapper.class))).thenReturn(List.of(order));
        when(payClient.tradeCheck(any(TradeCheckDto.class)))
                .thenReturn(ApiResponse.ok(payCheckVo(PayBillStatus.PAY.getCode())));
        when(orderService.convergePaidOrder(ORDER_NUMBER_1)).thenReturn(true);

        task.runCancelTask();

        verify(payClient, timeout(2000)).tradeCheck(any(TradeCheckDto.class));
        verify(orderService, timeout(2000)).convergePaidOrder(ORDER_NUMBER_1);
        verify(orderService, never()).cancel(any(OrderCancelDto.class));
    }

    @Test
    void runCancelTask_channelPaidButConvergeFails_keepsOrderForNextRound() throws Exception {
        Order order = new Order();
        order.setOrderNumber(ORDER_NUMBER_1);
        order.setOrderStatus(OrderStatus.NO_PAY.getCode());
        order.setPayOrderType(PayChannel.ALIPAY.getCode());

        when(orderMapper.selectList(any(Wrapper.class))).thenReturn(List.of(order));
        when(payClient.tradeCheck(any(TradeCheckDto.class)))
                .thenReturn(ApiResponse.ok(payCheckVo(PayBillStatus.PAY.getCode())));
        when(orderService.convergePaidOrder(ORDER_NUMBER_1)).thenReturn(false);

        task.runCancelTask();

        verify(orderService, timeout(2000)).convergePaidOrder(ORDER_NUMBER_1);
        verify(orderService, never()).cancel(any(OrderCancelDto.class));
    }

    @Test
    void runCancelTask_tradeCheckFailedButStatusPaid_cancelsInsteadOfConverging() throws Exception {
        Order order = new Order();
        order.setOrderNumber(ORDER_NUMBER_1);
        order.setOrderStatus(OrderStatus.NO_PAY.getCode());
        order.setPayOrderType(PayChannel.ALIPAY.getCode());

        when(orderMapper.selectList(any(Wrapper.class))).thenReturn(List.of(order));
        when(payClient.tradeCheck(any(TradeCheckDto.class)))
                .thenReturn(ApiResponse.ok(payCheckVo(PayBillStatus.PAY.getCode(), false)));

        task.runCancelTask();

        // 先等本轮真的跑到渠道查询，再断言“没有补正”，否则异步 runner 还没跑完就能通过
        verify(payClient, timeout(2000)).tradeCheck(any(TradeCheckDto.class));
        verify(orderService, never()).convergePaidOrder(ORDER_NUMBER_1);
        verify(orderService, timeout(2000)).cancel(any(OrderCancelDto.class));
    }

    @Test
    void runCancelTask_channelUnpaid_cancels() throws Exception {
        Order order = new Order();
        order.setOrderNumber(ORDER_NUMBER_1);
        order.setOrderStatus(OrderStatus.NO_PAY.getCode());
        order.setPayOrderType(PayChannel.ALIPAY.getCode());

        when(orderMapper.selectList(any(Wrapper.class))).thenReturn(List.of(order));
        when(payClient.tradeCheck(any(TradeCheckDto.class)))
                .thenReturn(ApiResponse.ok(payCheckVo(PayBillStatus.NO_PAY.getCode())));
        when(orderService.cancel(any(OrderCancelDto.class))).thenReturn(true);

        task.runCancelTask();

        verify(orderService, timeout(2000)).cancel(any(OrderCancelDto.class));
    }

    @Test
    void runCancelTask_channelQueryFails_stillCancels() throws Exception {
        Order order = new Order();
        order.setOrderNumber(ORDER_NUMBER_1);
        order.setOrderStatus(OrderStatus.NO_PAY.getCode());
        order.setPayOrderType(PayChannel.ALIPAY.getCode());

        when(orderMapper.selectList(any(Wrapper.class))).thenReturn(List.of(order));
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenThrow(new RuntimeException("channel down"));
        when(orderService.cancel(any(OrderCancelDto.class))).thenReturn(true);

        task.runCancelTask();

        // 渠道抖动不能让兜底关单整体停摆，否则座位会永远锁死
        verify(orderService, timeout(2000)).cancel(any(OrderCancelDto.class));
    }

    private TradeCheckVo payCheckVo(Integer payBillStatus) {
        return payCheckVo(payBillStatus, true);
    }

    private TradeCheckVo payCheckVo(Integer payBillStatus, boolean success) {
        TradeCheckVo vo = new TradeCheckVo();
        vo.setSuccess(success);
        vo.setPayBillStatus(payBillStatus);
        return vo;
    }

}
