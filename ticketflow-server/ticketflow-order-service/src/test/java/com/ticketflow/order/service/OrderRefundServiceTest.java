package com.ticketflow.order.service;

import com.ticketflow.order.service.refund.OrderRefundService;
import com.ticketflow.order.service.refund.OrderRefundSettleService;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.ticketflow.contract.client.PayClient;
import com.ticketflow.api.ApiResponse;
import com.ticketflow.contract.dto.RefundDto;
import com.ticketflow.contract.dto.RefundStatusDto;
import com.ticketflow.contract.dto.TradeCheckDto;
import com.ticketflow.order.entity.Order;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.PayBillStatus;
import com.ticketflow.enums.PayChannel;
import com.ticketflow.order.service.enums.PaymentReconcileResult;
import com.ticketflow.order.service.enums.ReconciliationStatus;
import com.ticketflow.enums.RefundStatus;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.observability.Metrics;
import com.ticketflow.contract.vo.RefundStatusVo;
import com.ticketflow.contract.vo.TradeCheckVo;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 「渠道已收款、本地订单已取消」这条资金链路的单元测试：发起关闭退款、确认到账、单笔支付对账、对账状态落库。
 * <p>
 * 三条入口（支付回调 / 用户端轮询 / 定时对账）都收敛到 {@link OrderRefundService}，
 * 所以这里的用例是资金安全的唯一守门处。重点守住两条：
 * <ul>
 *   <li><b>不盲退</b>：渠道没收到钱就绝不发起退款（抢票场景里绝大多数被取消的订单都是没付过钱的）；</li>
 *   <li><b>不把受理当到账</b>：只有退款单状态 =2 才置已退单，否则返回失败、打对账异常标记，等下一轮重试。</li>
 * </ul>
 * 幂等键由「订单号 + 原支付金额」推导，不依赖任何本地存储，重试天然复用同一退款单号。
 */
class OrderRefundServiceTest {

    private static final Long ORDER_NUMBER = 1001L;
    private static final BigDecimal ORDER_PRICE = new BigDecimal("100.00");

    private OrderRefundService orderRefundService;
    private PayClient payClient;
    private OrderMapper orderMapper;
    private OrderRefundSettleService orderRefundSettleService;
    private SimpleMeterRegistry meterRegistry;

    @BeforeEach
    void setUp() {
        payClient = mock(PayClient.class);
        orderMapper = mock(OrderMapper.class);
        orderRefundSettleService = mock(OrderRefundSettleService.class);
        meterRegistry = new SimpleMeterRegistry();
        orderRefundService = new OrderRefundService(payClient, orderMapper, orderRefundSettleService, meterRegistry);
    }

    // ==================== 发起关闭退款 refundClosedOrder ====================

    @Test
    void refundClosedOrder退款确认到账时完成本地收尾() {
        when(payClient.refund(any(RefundDto.class))).thenReturn(ApiResponse.ok("refund"));
        stubRefundStatusConfirmed();
        when(orderRefundSettleService.settleRefund(anyLong())).thenReturn(true);

        assertTrue(orderRefundService.refundClosedOrder(String.valueOf(ORDER_NUMBER), ORDER_PRICE,
                PayChannel.ALIPAY.getValue()));

        ArgumentCaptor<RefundDto> refundCaptor = ArgumentCaptor.forClass(RefundDto.class);
        verify(payClient).refund(refundCaptor.capture());
        assertEquals(String.valueOf(ORDER_NUMBER), refundCaptor.getValue().getOrderNumber());
        assertEquals(PayChannel.ALIPAY.getValue(), refundCaptor.getValue().getChannel());
        assertEquals("延迟订单关闭", refundCaptor.getValue().getReason());
        // 幂等键必须稳定：同一订单 + 金额的重试要复用同一 outRefundNo，否则渠道会二次退款
        assertEquals("closed-refund:1001:100.00", refundCaptor.getValue().getRefundRequestId());
        verify(orderRefundSettleService).settleRefund(ORDER_NUMBER);
    }

    @Test
    void refundClosedOrder渠道拒绝退款时返回失败且不碰本地订单() {
        when(payClient.refund(any(RefundDto.class))).thenReturn(ApiResponse.error(500, "退款失败"));

        assertFalse(orderRefundService.refundClosedOrder(String.valueOf(ORDER_NUMBER), ORDER_PRICE,
                PayChannel.ALIPAY.getValue()));

        verify(orderRefundSettleService, never()).settleRefund(anyLong());
        // 也不应该去查退款单：钱根本没退出去
        verify(payClient, never()).refundStatus(any(RefundStatusDto.class));
    }

    @Test
    void refundClosedOrder退款受理但未确认到账时不置已退单并打对账异常标记() {
        when(payClient.refund(any(RefundDto.class))).thenReturn(ApiResponse.ok("refund"));
        // 渠道受理了退款，但退款单还是 0 态：钱不一定已经退给用户
        stubRefundStatusUnconfirmed();

        assertFalse(orderRefundService.refundClosedOrder(String.valueOf(ORDER_NUMBER), ORDER_PRICE,
                PayChannel.ALIPAY.getValue()));

        // 绝不能置已退单：受理当到账就是资损
        verify(orderRefundSettleService, never()).settleRefund(anyLong());
        // 订单保持已取消 + 打上对账异常标记，让对账任务继续把它拎出来重试
        ArgumentCaptor<Order> orderCaptor = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).update(orderCaptor.capture(), any(Wrapper.class));
        assertEquals(ReconciliationStatus.RECONCILIATION_FAIL.getCode(),
                orderCaptor.getValue().getPayReconciliationStatus());
        assertEquals(1.0, counter(Metrics.RESULT_UNCONFIRMED));
    }

    @Test
    void refundClosedOrder退款确认到账但本地收尾失败时返回失败() {
        when(payClient.refund(any(RefundDto.class))).thenReturn(ApiResponse.ok("refund"));
        stubRefundStatusConfirmed();
        // 钱已经退出去，本地却没推进成功：必须返回失败让调用方重试（应答成功会让这笔退款永久丢掉重试入口）
        when(orderRefundSettleService.settleRefund(anyLong())).thenReturn(false);

        assertFalse(orderRefundService.refundClosedOrder(String.valueOf(ORDER_NUMBER), ORDER_PRICE,
                PayChannel.ALIPAY.getValue()));

        verify(orderRefundSettleService).settleRefund(ORDER_NUMBER);
    }

    @Test
    void refundClosedOrder本地收尾抛异常时返回失败而不外抛() {
        when(payClient.refund(any(RefundDto.class))).thenReturn(ApiResponse.ok("refund"));
        stubRefundStatusConfirmed();
        when(orderRefundSettleService.settleRefund(anyLong())).thenThrow(new RuntimeException("数据库抖动"));

        assertFalse(orderRefundService.refundClosedOrder(String.valueOf(ORDER_NUMBER), ORDER_PRICE,
                PayChannel.ALIPAY.getValue()));
    }

    // ==================== 未确认退款的重新确认 reconfirmRefund ====================

    @Test
    void reconfirmRefund退款单已确认到账时完成本地收尾() {
        stubRefundStatusConfirmed();
        when(orderRefundSettleService.settleRefund(anyLong())).thenReturn(true);

        assertTrue(orderRefundService.reconfirmRefund(buildOrder()));

        verify(orderRefundSettleService).settleRefund(ORDER_NUMBER);
    }

    @Test
    void reconfirmRefund退款单仍未确认时不收尾并保留对账重试入口() {
        stubRefundStatusUnconfirmed();

        assertFalse(orderRefundService.reconfirmRefund(buildOrder()));

        verify(orderRefundSettleService, never()).settleRefund(anyLong());
        // 退款单号由「订单号 + 原支付金额」推导，重试时不依赖任何本地存储
        ArgumentCaptor<RefundStatusDto> refundStatusCaptor = ArgumentCaptor.forClass(RefundStatusDto.class);
        verify(payClient).refundStatus(refundStatusCaptor.capture());
        assertEquals("1001", refundStatusCaptor.getValue().getOutOrderNo());
        assertEquals("closed-refund:1001:100.00", refundStatusCaptor.getValue().getOutRefundNo());
    }

    // ==================== 支付对账 reconcilePayment ====================

    @Test
    void reconcilePayment没有渠道时不做任何事() {
        Order order = buildOrder();
        order.setPayOrderType(null);

        assertEquals(PaymentReconcileResult.NO_CHANNEL, orderRefundService.reconcilePayment(order));

        verify(payClient, never()).tradeCheck(any());
        verify(payClient, never()).refund(any());
    }

    @Test
    void reconcilePayment渠道未支付时不退款() {
        Order order = buildOrder();
        order.setPayOrderType(PayChannel.ALIPAY.getCode());
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenReturn(ApiResponse.ok(tradeCheckVo(false)));

        assertEquals(PaymentReconcileResult.NOT_PAID, orderRefundService.reconcilePayment(order));

        // 抢票场景里绝大多数被取消的订单都是没付过钱的，不能“盲退”
        verify(payClient, never()).refund(any());
    }

    @Test
    void reconcilePayment渠道已支付但本地已取消时退款() {
        Order order = buildOrder();
        order.setPayOrderType(PayChannel.ALIPAY.getCode());
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenReturn(ApiResponse.ok(tradeCheckVo(true)));
        when(payClient.refund(any(RefundDto.class))).thenReturn(ApiResponse.ok("refund"));
        stubRefundStatusConfirmed();
        when(orderRefundSettleService.settleRefund(anyLong())).thenReturn(true);

        assertEquals(PaymentReconcileResult.REFUNDED, orderRefundService.reconcilePayment(order));

        ArgumentCaptor<RefundDto> refundCaptor = ArgumentCaptor.forClass(RefundDto.class);
        verify(payClient).refund(refundCaptor.capture());
        assertEquals(String.valueOf(ORDER_NUMBER), refundCaptor.getValue().getOrderNumber());
        assertEquals(PayChannel.ALIPAY.getValue(), refundCaptor.getValue().getChannel());
        // 退款成功后由本地收尾 bean 把订单推进到已退单（CAS + 子表 + 退款时间 + 对账标记）
        verify(orderRefundSettleService).settleRefund(ORDER_NUMBER);
    }

    @Test
    void reconcilePayment退款成功但本地收尾失败时返回失败等下轮重试() {
        Order order = buildOrder();
        order.setPayOrderType(PayChannel.ALIPAY.getCode());
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenReturn(ApiResponse.ok(tradeCheckVo(true)));
        when(payClient.refund(any(RefundDto.class))).thenReturn(ApiResponse.ok("refund"));
        stubRefundStatusConfirmed();
        when(orderRefundSettleService.settleRefund(anyLong())).thenReturn(false);

        // 钱已退但本地没落：报 REFUND_FAILED，订单保持已取消 + 待对账，下一轮继续（退款幂等键防二次退款）
        assertEquals(PaymentReconcileResult.REFUND_FAILED, orderRefundService.reconcilePayment(order));

        verify(orderRefundSettleService).settleRefund(ORDER_NUMBER);
    }

    @Test
    void reconcilePayment退款失败时返回失败交下轮重试() {
        Order order = buildOrder();
        order.setPayOrderType(PayChannel.ALIPAY.getCode());
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenReturn(ApiResponse.ok(tradeCheckVo(true)));
        when(payClient.refund(any(RefundDto.class))).thenReturn(ApiResponse.error(500, "退款失败"));

        assertEquals(PaymentReconcileResult.REFUND_FAILED, orderRefundService.reconcilePayment(order));

        // 退款失败不置退款状态（保持已取消，下一轮还会被扫到重试）
        verify(orderMapper, never()).update(any(Order.class), any(Wrapper.class));
        verify(orderRefundSettleService, never()).settleRefund(anyLong());
    }

    @Test
    void reconcilePayment查渠道失败时返回失败交下轮重试() {
        Order order = buildOrder();
        order.setPayOrderType(PayChannel.ALIPAY.getCode());
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenReturn(ApiResponse.error(500, "渠道不可用"));

        assertEquals(PaymentReconcileResult.CHECK_FAILED, orderRefundService.reconcilePayment(order));

        verify(payClient, never()).refund(any());
    }

    @Test
    void reconcilePayment查渠道抛异常时返回失败交下轮重试() {
        Order order = buildOrder();
        order.setPayOrderType(PayChannel.ALIPAY.getCode());
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenThrow(new RuntimeException("超时"));

        assertEquals(PaymentReconcileResult.CHECK_FAILED, orderRefundService.reconcilePayment(order));

        verify(payClient, never()).refund(any());
    }

    @Test
    void reconcilePayment退款单状态查询失败时按未确认处理且不置已退单() {
        Order order = buildOrder();
        order.setPayOrderType(PayChannel.ALIPAY.getCode());
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenReturn(ApiResponse.ok(tradeCheckVo(true)));
        when(payClient.refund(any(RefundDto.class))).thenReturn(ApiResponse.ok("refund"));
        when(payClient.refundStatus(any(RefundStatusDto.class))).thenReturn(ApiResponse.error(500, "pay服务不可用"));

        assertEquals(PaymentReconcileResult.REFUND_FAILED, orderRefundService.reconcilePayment(order));

        verify(orderRefundSettleService, never()).settleRefund(anyLong());
    }

    @Test
    void reconcilePayment退款单状态查询抛异常时按未确认处理且不置已退单() {
        Order order = buildOrder();
        order.setPayOrderType(PayChannel.ALIPAY.getCode());
        when(payClient.tradeCheck(any(TradeCheckDto.class))).thenReturn(ApiResponse.ok(tradeCheckVo(true)));
        when(payClient.refund(any(RefundDto.class))).thenReturn(ApiResponse.ok("refund"));
        when(payClient.refundStatus(any(RefundStatusDto.class))).thenThrow(new RuntimeException("超时"));

        assertEquals(PaymentReconcileResult.REFUND_FAILED, orderRefundService.reconcilePayment(order));

        verify(orderRefundSettleService, never()).settleRefund(anyLong());
    }

    // ==================== 对账状态落库 markPaymentReconciled ====================

    @Test
    void markPaymentReconciled写入对账状态与编辑时间() {
        orderRefundService.markPaymentReconciled(ORDER_NUMBER, ReconciliationStatus.RECONCILIATION_FAIL);

        ArgumentCaptor<Order> orderCaptor = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).update(orderCaptor.capture(), any(Wrapper.class));
        assertEquals(ReconciliationStatus.RECONCILIATION_FAIL.getCode(),
                orderCaptor.getValue().getPayReconciliationStatus());
        assertNotNull(orderCaptor.getValue().getEditTime());
    }

    @Test
    void markPaymentReconciled写库异常时静默吞掉() {
        when(orderMapper.update(any(Order.class), any(Wrapper.class))).thenThrow(new RuntimeException("数据库抖动"));

        // 对账状态只影响“会不会重复核对一遍”，写不进去不能影响资金结果
        orderRefundService.markPaymentReconciled(ORDER_NUMBER, ReconciliationStatus.RECONCILIATION_FAIL);
    }

    // ==================== 辅助 ====================

    private Order buildOrder() {
        Order order = new Order();
        order.setId(1L);
        order.setOrderNumber(ORDER_NUMBER);
        order.setOrderPrice(ORDER_PRICE);
        order.setOrderStatus(OrderStatus.CANCEL.getCode());
        return order;
    }

    private TradeCheckVo tradeCheckVo(boolean paid) {
        TradeCheckVo tradeCheckVo = new TradeCheckVo();
        tradeCheckVo.setSuccess(true);
        tradeCheckVo.setPayBillStatus(paid ? PayBillStatus.PAY.getCode() : PayBillStatus.NO_PAY.getCode());
        return tradeCheckVo;
    }

    /**
     * 退款单已被渠道确认到账（refundStatus=2）。
     * 退款「受理成功」不等于「钱已到账」，订单侧只有拿到 2 才允许置已退单。
     */
    private void stubRefundStatusConfirmed() {
        RefundStatusVo refundStatusVo = new RefundStatusVo();
        refundStatusVo.setRefundStatus(RefundStatus.REFUND_SUCCESS.getCode());
        when(payClient.refundStatus(any(RefundStatusDto.class))).thenReturn(ApiResponse.ok(refundStatusVo));
    }

    /** 退款单仍是受理待确认（0 态）：钱可能已经退出去了，也可能没有，一律按未确认处理。 */
    private void stubRefundStatusUnconfirmed() {
        RefundStatusVo refundStatusVo = new RefundStatusVo();
        refundStatusVo.setRefundStatus(RefundStatus.REFUND_ACCEPT.getCode());
        when(payClient.refundStatus(any(RefundStatusDto.class))).thenReturn(ApiResponse.ok(refundStatusVo));
    }

    private double counter(String result) {
        Counter counter = meterRegistry.find(Metrics.ORDER_REFUND_SETTLE_TOTAL)
                .tag(Metrics.RESULT, result).counter();
        return counter == null ? 0.0 : counter.count();
    }
}
