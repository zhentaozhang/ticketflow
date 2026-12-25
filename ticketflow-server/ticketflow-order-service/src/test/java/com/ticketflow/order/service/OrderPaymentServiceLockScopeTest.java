package com.ticketflow.order.service;

import com.ticketflow.order.service.order.OrderLifecycleService;
import com.ticketflow.order.service.order.OrderQueryService;
import com.ticketflow.order.service.payment.OrderPaymentService;
import com.ticketflow.order.service.refund.OrderRefundApplyService;
import com.ticketflow.order.service.refund.OrderRefundService;

import com.ticketflow.contract.client.PayClient;
import com.ticketflow.api.ApiResponse;
import com.ticketflow.order.config.OrderProperties;
import com.ticketflow.order.dto.OrderPayCheckDto;
import com.ticketflow.contract.dto.TradeCheckDto;
import com.ticketflow.order.entity.Order;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.PayBillStatus;
import com.ticketflow.enums.PayChannel;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.redisson.servicelock.LockType;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.order.vo.OrderPayCheckVo;
import com.ticketflow.contract.vo.TradeCheckVo;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 「锁内不做远程调用」的结构性守卫。
 * <p>
 * 这条约束没法靠读代码长期保证：{@code @ServiceLock} 加在方法上看起来无害，
 * 但只要方法体里混进一次渠道查询，持锁时间就从毫秒变成秒级，高并发下表现为
 * 「大面积 tryLock 超时」——而超时指标只会说"锁抢不到"，不会说"锁被谁占了多久"。
 * <p>
 * 所以这里用「渠道调用发生时，订单锁是否已被持有」来直接断言顺序，
 * 而不是断言耗时（耗时断言在不同机器上不稳定）。
 */
@ExtendWith(MockitoExtension.class)
class OrderPaymentServiceLockScopeTest {

    private static final Long ORDER_NUMBER = 2001L;

    @Mock
    private OrderMapper orderMapper;

    @Mock
    private OrderQueryService orderQueryService;

    @Mock
    private OrderLifecycleService orderLifecycleService;

    @Mock
    private OrderRefundService orderRefundService;

    @Mock
    private PayClient payClient;

    @Mock
    private OrderProperties orderProperties;

    @Mock
    private ServiceLockTool serviceLockTool;

    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

    private OrderPaymentService orderPaymentService;

    /** 订单锁当前是否被持有——用来在渠道调用内部做断言。 */
    private final AtomicBoolean lockHeld = new AtomicBoolean(false);

    @BeforeEach
    void setUp() throws Exception {
        orderPaymentService = new OrderPaymentService(orderMapper, orderQueryService, orderLifecycleService,
                orderRefundService, payClient, orderProperties, serviceLockTool, meterRegistry);
        RLock lock = mock(RLock.class);
        lenient().when(serviceLockTool.getLock(any(LockType.class), anyString(), any(String[].class)))
                .thenReturn(lock);
        lenient().when(lock.tryLock(anyLong(), any(TimeUnit.class))).thenAnswer(invocation -> {
            lockHeld.set(true);
            return true;
        });
        lenient().when(lock.isHeldByCurrentThread()).thenReturn(true);
        lenient().doAnswer(invocation -> {
            lockHeld.set(false);
            return null;
        }).when(lock).unlock();
    }

    @Test
    @DisplayName("payCheck：渠道查询发生在订单锁之外")
    void tradeCheckHappensOutsideOrderLock() {
        when(orderMapper.selectOne(any())).thenReturn(order(OrderStatus.NO_PAY.getCode()));
        // 关键断言：渠道被调用时，订单锁必须还没拿到
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenAnswer(invocation -> {
            assertFalse(lockHeld.get(), "渠道查询发生时订单锁已被持有——锁内远程调用又回来了");
            return ApiResponse.ok(paidTradeCheck());
        });

        OrderPayCheckVo vo = orderPaymentService.payCheck(payCheckDto());

        assertEquals(OrderStatus.PAY.getCode(), vo.getOrderStatus());
        verify(orderLifecycleService).updateOrderRelatedData(ORDER_NUMBER, OrderStatus.PAY);
    }

    @Test
    @DisplayName("payCheck：状态落库发生在订单锁之内")
    void stateUpdateHappensInsideOrderLock() {
        when(orderMapper.selectOne(any())).thenReturn(order(OrderStatus.NO_PAY.getCode()));
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenReturn(ApiResponse.ok(paidTradeCheck()));
        // 状态迁移必须持锁：锁只降冲突，正确性靠"锁内重读 + 状态机 + 条件更新"
        doAnswerLockedCheck(orderLifecycleService, lockHeld);

        orderPaymentService.payCheck(payCheckDto());

        InOrder inOrder = inOrder(payClient, orderLifecycleService);
        inOrder.verify(payClient).tradeCheck(any(TradeCheckDto.class));
        inOrder.verify(orderLifecycleService).updateOrderRelatedData(ORDER_NUMBER, OrderStatus.PAY);
    }

    @Test
    @DisplayName("payCheck：终态订单（退款中）直接返回，既不查渠道也不加锁")
    void terminalOrderSkipsRemoteCallAndLock() {
        when(orderMapper.selectOne(any())).thenReturn(order(OrderStatus.REFUNDING.getCode()));

        orderPaymentService.payCheck(payCheckDto());

        verify(payClient, never()).tradeCheck(any(TradeCheckDto.class));
        verify(serviceLockTool, never()).getLock(any(), anyString(), any());
    }

    @Test
    @DisplayName("payCheck：订单状态已与渠道一致时不做任何写操作")
    void consistentStateSkipsUpdate() {
        when(orderMapper.selectOne(any())).thenReturn(order(OrderStatus.PAY.getCode()));
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenReturn(ApiResponse.ok(paidTradeCheck()));

        orderPaymentService.payCheck(payCheckDto());

        verify(orderLifecycleService, never()).updateOrderRelatedData(any(), any());
        verify(serviceLockTool, never()).getLock(any(), anyString(), any());
    }

    @Test
    @DisplayName("convergePaidOrder：未支付订单在锁内补成已支付")
    void convergePaidOrderUpdatesNoPayInsideLock() {
        when(orderMapper.selectOne(any())).thenReturn(order(OrderStatus.NO_PAY.getCode()));

        assertTrue(orderPaymentService.convergePaidOrder(ORDER_NUMBER));

        verify(orderLifecycleService).updateOrderRelatedData(ORDER_NUMBER, OrderStatus.PAY);
    }

    @Test
    @DisplayName("convergePaidOrder：已是支付终态时直接成功，不重复写状态")
    void convergePaidOrderIsIdempotentForPaidOrder() {
        when(orderMapper.selectOne(any())).thenReturn(order(OrderStatus.PAY.getCode()));

        assertTrue(orderPaymentService.convergePaidOrder(ORDER_NUMBER));

        verify(orderLifecycleService, never()).updateOrderRelatedData(any(), any());
    }

    @Test
    @DisplayName("convergePaidOrder：已取消但渠道已收款时，在锁外发起退款")
    void convergePaidOrderRefundsCancelledOrderOutsideLock() {
        when(orderMapper.selectOne(any())).thenReturn(order(OrderStatus.CANCEL.getCode()));
        when(orderRefundService.refundClosedOrder(anyString(), any(), anyString())).thenAnswer(invocation -> {
            assertFalse(lockHeld.get(), "退款是远程调用，不能在订单锁内执行");
            return true;
        });

        assertTrue(orderPaymentService.convergePaidOrder(ORDER_NUMBER));

        verify(orderRefundService).refundClosedOrder(
                String.valueOf(ORDER_NUMBER), new java.math.BigDecimal("100.00"), PayChannel.ALIPAY.getValue());
    }

    @Test
    @DisplayName("convergePaidOrder：拿不到锁时返回失败，交给下轮任务重试")
    void convergePaidOrderReturnsFalseWhenLockUnavailable() throws Exception {
        RLock lock = mock(RLock.class);
        when(serviceLockTool.getLock(any(LockType.class), anyString(), any(String[].class))).thenReturn(lock);
        when(lock.tryLock(anyLong(), any(TimeUnit.class))).thenReturn(false);

        assertFalse(orderPaymentService.convergePaidOrder(ORDER_NUMBER));
        verify(orderLifecycleService, never()).updateOrderRelatedData(any(), any());
    }

    @Test
    @DisplayName("payCheck：锁内重读发现已是目标状态时按数据库值回显，不重复 CAS")
    void rereadInsideLockAvoidsRedundantCas() {
        // 第一次读（锁外）是未支付，锁内重读已是已支付 —— 模拟渠道查询期间回调先落地
        when(orderMapper.selectOne(any()))
                .thenReturn(order(OrderStatus.NO_PAY.getCode()))
                .thenReturn(order(OrderStatus.PAY.getCode()));
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenReturn(ApiResponse.ok(paidTradeCheck()));

        OrderPayCheckVo vo = orderPaymentService.payCheck(payCheckDto());

        assertEquals(OrderStatus.PAY.getCode(), vo.getOrderStatus());
        verify(orderLifecycleService, never()).updateOrderRelatedData(any(), any());
    }

    @Test
    @DisplayName("payCheck：拿不到订单锁时按数据库最新状态回显，不抛错")
    void lockTimeoutFallsBackToLatestState() throws Exception {
        when(orderMapper.selectOne(any())).thenReturn(order(OrderStatus.NO_PAY.getCode()));
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenReturn(ApiResponse.ok(paidTradeCheck()));
        RLock lock = mock(RLock.class);
        when(serviceLockTool.getLock(any(LockType.class), anyString(), any(String[].class))).thenReturn(lock);
        when(lock.tryLock(anyLong(), any(TimeUnit.class))).thenReturn(false);

        OrderPayCheckVo vo = orderPaymentService.payCheck(payCheckDto());

        // 另一条流程正在改这笔订单：不重试、不报错，按数据库状态回显
        assertEquals(OrderStatus.NO_PAY.getCode(), vo.getOrderStatus(),
                "拿不到锁时必须回显数据库里的真实状态，不能凭空构造一个状态");
        verify(orderLifecycleService, never()).updateOrderRelatedData(any(), any());
    }

    @Test
    @DisplayName("payCheck 方法上不能再出现 @ServiceLock（否则渠道查询会被重新包进锁里）")
    void payCheckMustNotBeAnnotatedWithServiceLock() throws Exception {
        // 上面的顺序断言只覆盖"方法体内部"的顺序；如果谁把注解加回方法上，
        // AOP 会在方法体外再包一层锁，而单测直接 new 出来的实例没有代理，抓不到。
        // 所以这里直接读注解——这是唯一能挡住"重新加上注解"的检查。
        java.lang.reflect.Method payCheck = OrderPaymentService.class
                .getMethod("payCheck", OrderPayCheckDto.class);
        assertFalse(payCheck.isAnnotationPresent(
                        com.ticketflow.redisson.servicelock.annotation.ServiceLock.class),
                "payCheck 不能再用 @ServiceLock 包整个方法：渠道查询必须留在锁外");
    }

    @Test
    @DisplayName("confirm 方法上不能再出现 @ServiceLock")
    void refundConfirmMustNotBeAnnotatedWithServiceLock() throws Exception {
        java.lang.reflect.Method confirm = OrderRefundApplyService.class
                .getMethod("confirm", Long.class, Long.class);
        assertFalse(confirm.isAnnotationPresent(
                        com.ticketflow.redisson.servicelock.annotation.ServiceLock.class),
                "confirm 不能再用 @ServiceLock 包整个方法：渠道查询/退款必须留在锁外");
    }

    // ==================== 辅助 ====================

    private void doAnswerLockedCheck(OrderLifecycleService lifecycleService, AtomicBoolean held) {
        try {
            org.mockito.Mockito.doAnswer(invocation -> {
                assertTrue(held.get(), "状态迁移必须在订单锁内执行");
                return null;
            }).when(lifecycleService).updateOrderRelatedData(any(), any());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private OrderPayCheckDto payCheckDto() {
        OrderPayCheckDto dto = new OrderPayCheckDto();
        dto.setOrderNumber(ORDER_NUMBER);
        dto.setPayChannelType(PayChannel.ALIPAY.getCode());
        return dto;
    }

    private TradeCheckVo paidTradeCheck() {
        TradeCheckVo vo = new TradeCheckVo();
        vo.setSuccess(true);
        vo.setPayBillStatus(PayBillStatus.PAY.getCode());
        return vo;
    }

    private Order order(Integer status) {
        Order order = new Order();
        order.setOrderNumber(ORDER_NUMBER);
        order.setOrderStatus(status);
        order.setUserId(1L);
        order.setProgramId(10L);
        order.setPayOrderType(PayChannel.ALIPAY.getCode());
        order.setOrderPrice(new java.math.BigDecimal("100.00"));
        return order;
    }
}
