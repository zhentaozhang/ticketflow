package com.ticketflow.order.service;

import com.ticketflow.order.service.order.OrderLifecycleService;
import com.ticketflow.order.service.order.OrderQueryService;
import com.ticketflow.order.service.payment.OrderPaymentService;
import com.ticketflow.order.service.refund.OrderRefundService;

import com.ticketflow.contract.client.PayClient;
import com.ticketflow.api.ApiResponse;
import com.ticketflow.order.config.OrderProperties;
import com.ticketflow.contract.dto.NotifyDto;
import com.ticketflow.order.entity.Order;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.PayChannel;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.redisson.servicelock.LockType;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.request.CustomizeRequestWrapper;
import com.ticketflow.contract.vo.NotifyVo;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;

import java.math.BigDecimal;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.ticketflow.constant.Constant.ALIPAY_NOTIFY_FAILURE_RESULT;
import static com.ticketflow.constant.Constant.ALIPAY_NOTIFY_SUCCESS_RESULT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 支付回调的锁边界：远程调用不得持有订单锁。
 * <p>
 * alipayNotify 的 CANCEL 分支必须在锁外调 refundClosedOrder——
 * 它内部会一路调到 pay-service 和渠道，不能放在订单锁里执行。
 * 渠道一慢，这笔订单的支付回调、取消、其它实例的状态推进全部排队等这把锁。
 * <p>
 * 这里不看源码字符串，而是用「退款发生时订单锁是否已被持有」直接断言顺序：
 * 只要谁把 refundClosedOrder 挪回锁内，断言就会失败，与代码怎么组织无关。
 */
@ExtendWith(MockitoExtension.class)
class AlipayNotifyLockScopeTest {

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

    /** 订单锁当前是否被持有——用来在退款调用内部做断言。 */
    private final AtomicBoolean lockHeld = new AtomicBoolean(false);

    private RLock lock;

    private OrderPaymentService orderPaymentService;

    @BeforeEach
    void setUp() throws Exception {
        orderPaymentService = new OrderPaymentService(orderMapper, orderQueryService, orderLifecycleService,
                orderRefundService, payClient, orderProperties, serviceLockTool, meterRegistry);
        lock = mock(RLock.class);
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
    @DisplayName("alipayNotify 的 CANCEL 分支必须先释放锁再退款")
    void cancelBranchReleasesLockBeforeRefund() {
        when(orderMapper.selectOne(any())).thenReturn(order(OrderStatus.CANCEL.getCode()));
        when(payClient.notify(any(NotifyDto.class))).thenReturn(ApiResponse.ok(paidNotify()));
        // 关键断言：渠道退款被调用时，订单锁必须已经释放
        when(orderRefundService.refundClosedOrder(anyString(), any(BigDecimal.class), anyString()))
                .thenAnswer(invocation -> {
                    assertFalse(lockHeld.get(), "渠道退款发生时订单锁仍被持有——锁内远程调用又回来了");
                    return true;
                });

        String result = orderPaymentService.alipayNotify(alipayRequest());

        assertEquals(ALIPAY_NOTIFY_SUCCESS_RESULT, result);
        verify(orderRefundService).refundClosedOrder(
                String.valueOf(ORDER_NUMBER), new BigDecimal("100.00"), PayChannel.ALIPAY.getValue());
        // 退款分支显式解锁后应把锁置空，finally 不能再重复解锁一次
        verify(lock, times(1)).unlock();
    }

    @Test
    @DisplayName("alipayNotify 拿不到订单锁时返回 failure，交给支付宝重试而不是丢单")
    void lockTimeoutReturnsFailureWithoutRefund() throws Exception {
        when(payClient.notify(any(NotifyDto.class))).thenReturn(ApiResponse.ok(paidNotify()));
        RLock unavailableLock = mock(RLock.class);
        when(serviceLockTool.getLock(any(LockType.class), anyString(), any(String[].class)))
                .thenReturn(unavailableLock);
        when(unavailableLock.tryLock(anyLong(), any(TimeUnit.class))).thenReturn(false);

        String result = orderPaymentService.alipayNotify(alipayRequest());

        assertEquals(ALIPAY_NOTIFY_FAILURE_RESULT, result);
        verify(orderRefundService, never()).refundClosedOrder(anyString(), any(), anyString());
        verify(orderMapper, never()).selectOne(any());
    }

    private CustomizeRequestWrapper alipayRequest() {
        CustomizeRequestWrapper request = mock(CustomizeRequestWrapper.class);
        lenient().when(request.getRequestBody()).thenReturn("out_trade_no=" + ORDER_NUMBER);
        return request;
    }

    private NotifyVo paidNotify() {
        NotifyVo notifyVo = new NotifyVo();
        notifyVo.setPayResult(ALIPAY_NOTIFY_SUCCESS_RESULT);
        notifyVo.setOutTradeNo(String.valueOf(ORDER_NUMBER));
        return notifyVo;
    }

    private Order order(Integer status) {
        Order order = new Order();
        order.setOrderNumber(ORDER_NUMBER);
        order.setOrderStatus(status);
        order.setUserId(1L);
        order.setProgramId(10L);
        order.setPayOrderType(PayChannel.ALIPAY.getCode());
        order.setOrderPrice(new BigDecimal("100.00"));
        return order;
    }
}
