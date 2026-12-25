package com.ticketflow.order.service.refund;

import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.contract.client.PayClient;
import com.ticketflow.api.ApiResponse;
import com.ticketflow.contract.dto.RefundDto;
import com.ticketflow.contract.dto.RefundStatusDto;
import com.ticketflow.contract.dto.TradeCheckDto;
import com.ticketflow.order.entity.Order;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.PayBillStatus;
import com.ticketflow.enums.PayChannel;
import com.ticketflow.order.service.enums.PaymentReconcileResult;
import com.ticketflow.order.service.enums.ReconciliationStatus;
import com.ticketflow.enums.RefundStatus;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.util.DateUtils;
import com.ticketflow.contract.vo.RefundStatusVo;
import com.ticketflow.contract.vo.TradeCheckVo;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * 「渠道已收款、本地订单已取消」时的退款与对账：发起关闭退款、确认退款到账、单笔支付对账。
 * <p>
 * 为什么从 {@link OrderService} 里拆出来：这三个动作有三条入口——支付回调（{@code alipayNotify}）、
 * 用户端轮询（{@code payCheck}）、定时对账（{@code PaymentReconciliationTask}），
 * 都需要「组 RefundDto + 幂等键 + 查退款单状态 + 本地收尾」的流程。
 * 收敛到一个 bean 后，资金相关的判定只有一份实现。
 * <p>
 * 资金顺序不可颠倒：先向渠道发起退款（幂等键保证重试不二次退款），再确认退款单到账，最后做本地收尾。
 * 只认 {@code refundStatus=2}（渠道确认已退款）：支付宝「受理即成功」、微信「受理中」都可能还没把钱退给用户，
 * 只凭受理就把订单置已退单，等于把受理当到账。
 * <p>
 * 本类不持有 {@link OrderService}，依赖单向（OrderService → OrderRefundService → OrderRefundSettleService），
 * 不会形成循环依赖。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderRefundService {

    /**
     * 「关闭退款」的幂等键前缀。键 = 前缀 + 订单号 + 原支付金额，重试天然复用同一退款单号，
     * 对账任务正是靠它重新定位退款单，不需要额外存储。
     */
    private static final String CLOSED_REFUND_KEY_PREFIX = "closed-refund:";

    /**
     * 退款原因：这一族退款的唯一成因是「订单超时关闭后钱才到账」，写死便于渠道侧对账归类。
     */
    private static final String CLOSED_REFUND_REASON = "延迟订单关闭";

    private final PayClient payClient;
    private final OrderMapper orderMapper;
    private final OrderRefundSettleService orderRefundSettleService;
    /** 退款/对账指标（registry 缺失时 {@link BusinessMetrics} 静默降级） */
    private final MeterRegistry meterRegistry;

    /**
     * 对「支付已到账、但订单已关闭（已取消）」的订单发起退款，并把订单置为已退单。
     * 退款失败必须返回 false 让调用方重试（回调应答失败 / 对账下一轮）——当成成功会让这笔退款永久丢失。
     *
     * @param outTradeNo 支付侧订单号（等于本地订单号）
     * @param amount     原支付金额
     * @param channel    支付渠道值（{@link PayChannel#getValue()}）
     * @return true = 退款已确认到账且本地已置为已退单
     */
    public boolean refundClosedOrder(String outTradeNo, BigDecimal amount, String channel) {
        RefundDto refundDto = new RefundDto();
        refundDto.setOrderNumber(outTradeNo);
        refundDto.setAmount(amount);
        refundDto.setChannel(channel);
        refundDto.setReason(CLOSED_REFUND_REASON);
        // 稳定幂等键：同一订单 + 金额的关闭退款重试复用同一 outRefundNo，避免二次退款
        refundDto.setRefundRequestId(closedRefundNo(outTradeNo, amount));
        ApiResponse<String> response = payClient.refund(refundDto);
        if (!Objects.equals(response.getCode(), BaseCode.SUCCESS.getCode())) {
            log.error("pay服务退款失败 dto : {} response : {}", JSON.toJSONString(refundDto), JSON.toJSONString(response));
            return false;
        }
        // 退款请求成功 ≠ 钱已到账：只有退款单状态 =2 才做本地收尾（主表 CAS 置已退单 + 退款时间 +
        // 对账标记 + 购票人子表）。未确认时必须返回 false：应答成功会让这笔退款永久丢掉重试入口。
        if (!confirmRefundAndSettle(Long.parseLong(outTradeNo), resolveOutRefundNo(response, refundDto))) {
            return false;
        }
        log.info("订单已关闭，退款确认到账并置为已退单 outTradeNo : {}", outTradeNo);
        return true;
    }

    /**
     * 重新确认「关闭退款」是否已到账，并做本地收尾。对账任务用它重试「已受理但未确认」的退款：
     * 退款单号由 {@link #closedRefundNo} 推导，不依赖任何本地存储。
     *
     * @return true = 已确认到账且本地已置为已退单
     */
    public boolean reconfirmRefund(Order order) {
        return confirmRefundAndSettle(order.getOrderNumber(),
                closedRefundNo(String.valueOf(order.getOrderNumber()), order.getOrderPrice()));
    }

    /**
     * 支付对账（定时兜底用）：向渠道确认这一笔的真实结果，并只在「渠道确实收了钱」时收尾。
     * <p>
     * 要解决的问题：回调丢失时会出现「用户付了钱、订单却被超时取消」，
     * 而唯一的发现途径就是<b>主动问渠道</b>——渠道侧确实有这笔交易，我们的回调没收到。
     * <p>
     * 两个刻意的设计：
     * <ul>
     *   <li><b>先查渠道再退款，不做“盲退”</b>。抢票场景里绝大多数被取消的订单是“用户根本没付钱”，
     *       盲退不但无效（支付服务会因“账单不是已支付”而拒绝），还会把大量无效请求压到支付服务上；</li>
     *   <li><b>不把订单“补成已支付”</b>。发现“渠道已支付 + 本地已取消”时只走退款：
     *       这单被取消后座位可能已经卖给别人了，事后补成已支付会变成一票两卖，
     *       退款是唯一安全的结果（和回调里的处理保持一致）。</li>
     * </ul>
     *
     * @param order 待核对的订单（渠道从 {@code payOrderType} 取）
     * @return 本次核对的结果，调用方据此更新对账状态与指标
     */
    public PaymentReconcileResult reconcilePayment(Order order) {
        PayChannel payChannel = PayChannel.getRc(order.getPayOrderType());
        if (Objects.isNull(payChannel)) {
            // 从没发起过支付（发起支付时才会落 payOrderType），没有渠道可查
            return PaymentReconcileResult.NO_CHANNEL;
        }
        TradeCheckDto tradeCheckDto = new TradeCheckDto();
        tradeCheckDto.setOutTradeNo(String.valueOf(order.getOrderNumber()));
        tradeCheckDto.setChannel(payChannel.getValue());
        ApiResponse<TradeCheckVo> tradeCheckResponse;
        try {
            tradeCheckResponse = payClient.tradeCheck(tradeCheckDto);
        } catch (Exception e) {
            log.error("支付对账：查渠道异常 orderNumber : {}", order.getOrderNumber(), e);
            return PaymentReconcileResult.CHECK_FAILED;
        }
        TradeCheckVo tradeCheckVo = tradeCheckResponse.getData();
        if (!Objects.equals(tradeCheckResponse.getCode(), BaseCode.SUCCESS.getCode()) || Objects.isNull(tradeCheckVo)) {
            log.error("支付对账：查渠道失败 orderNumber : {} response : {}",
                    order.getOrderNumber(), JSON.toJSONString(tradeCheckResponse));
            return PaymentReconcileResult.CHECK_FAILED;
        }
        // 账单已在退款中：这笔钱正在退，对账不能把它当成「渠道没收到钱」重来一遍，
        // 否则会重复发起退款。REFUNDING 不是一个「Paid 与否」的答案，而是「已经在处理」，
        // 单独返回，让调用方（PaymentReconciliationTask）知道这不是漏收而是已接管。
        if (Objects.equals(tradeCheckVo.getPayBillStatus(), PayBillStatus.REFUNDING.getCode())) {
            log.info("支付对账：账单已在退款中，跳过 orderNumber : {}", order.getOrderNumber());
            return PaymentReconcileResult.REFUNDING;
        }
        // 渠道没收到钱：这是绝大多数“取消了但从未支付”的订单，不用做任何事
        if (!tradeCheckVo.isSuccess()
                || !Objects.equals(tradeCheckVo.getPayBillStatus(), PayBillStatus.PAY.getCode())) {
            return PaymentReconcileResult.NOT_PAID;
        }
        // 渠道确实收了钱，而本地这单已经是已取消 —— 回调丢了才会出现的状态，退款
        log.warn("支付对账：渠道已支付但本地订单已取消，进入退款 orderNumber : {}", order.getOrderNumber());
        boolean refunded = refundClosedOrder(String.valueOf(order.getOrderNumber()),
                order.getOrderPrice(), payChannel.getValue());
        return refunded ? PaymentReconcileResult.REFUNDED : PaymentReconcileResult.REFUND_FAILED;
    }

    /**
     * 更新支付对账状态。写入失败不回滚、也不抛异常：它只影响“会不会重复核对一遍”，不影响资金结果。
     *
     * @param orderNumber 订单号
     * @param status      对账状态
     */
    public void markPaymentReconciled(Long orderNumber, ReconciliationStatus status) {
        Order updateOrder = new Order();
        updateOrder.setPayReconciliationStatus(status.getCode());
        updateOrder.setEditTime(DateUtils.now());
        try {
            orderMapper.update(updateOrder, Wrappers.lambdaUpdate(Order.class)
                    .eq(Order::getOrderNumber, orderNumber));
        } catch (Exception e) {
            log.error("支付对账状态更新失败 orderNumber : {} status : {}", orderNumber, status.getCode(), e);
        }
    }

    /**
     * 退款「到账确认 + 本地收尾」。
     * <p>
     * 只认退款单状态 {@code refundStatus=2}（渠道确认已退款）：支付宝「受理即成功」、微信「受理中」
     * 都可能还没把钱退给用户，只凭退款请求返回成功就置已退单，等于把受理当到账。
     * <p>
     * 未确认时把订单标记成「对账有问题」（{@code pay_reconciliation_status=-1}），
     * 让支付对账任务继续把这单拎出来重试——否则它会随着取消时间的推移被 30 分钟窗口筛掉，
     * 变成一笔「系统显示已取消、钱却没退」的静默差异。
     *
     * @return true = 已确认到账且本地收尾完成
     */
    private boolean confirmRefundAndSettle(Long orderNumber, String outRefundNo) {
        Integer refundStatus = queryRefundStatus(String.valueOf(orderNumber), outRefundNo);
        if (!Objects.equals(refundStatus, RefundStatus.REFUND_SUCCESS.getCode())) {
            log.error("退款已受理但渠道尚未确认到账，订单保持已取消等待对账重试 orderNumber : {} outRefundNo : {} refundStatus : {}",
                    orderNumber, outRefundNo, refundStatus);
            BusinessMetrics.increment(meterRegistry, Metrics.ORDER_REFUND_SETTLE_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_UNCONFIRMED);
            markPaymentReconciled(orderNumber, ReconciliationStatus.RECONCILIATION_FAIL);
            return false;
        }
        boolean settled;
        try {
            settled = orderRefundSettleService.settleRefund(orderNumber);
        } catch (Exception e) {
            log.error("退款确认到账但本地收尾异常，待渠道/对账重试 orderNumber : {}", orderNumber, e);
            return false;
        }
        if (!settled) {
            log.error("退款确认到账但本地收尾未完成，待渠道/对账重试 orderNumber : {}", orderNumber);
        }
        return settled;
    }

    /**
     * 「关闭退款」的幂等键：订单号 + 原支付金额固定推导，重试天然复用同一退款单号。
     * 对账任务正是靠它重新定位退款单，不需要额外存储。
     */
    private static String closedRefundNo(String outTradeNo, BigDecimal amount) {
        return CLOSED_REFUND_KEY_PREFIX + outTradeNo + ":" + amount.toPlainString();
    }

    /**
     * 查询退款单状态。查不到/查失败一律返回 null（调用方按「未确认」处理）：
     * 宁可让对账继续重试，也不能凭猜测定资金终态。
     */
    private Integer queryRefundStatus(String outOrderNo, String outRefundNo) {
        RefundStatusDto refundStatusDto = new RefundStatusDto();
        refundStatusDto.setOutOrderNo(outOrderNo);
        refundStatusDto.setOutRefundNo(outRefundNo);
        try {
            ApiResponse<RefundStatusVo> response = payClient.refundStatus(refundStatusDto);
            if (Objects.equals(response.getCode(), BaseCode.SUCCESS.getCode()) && Objects.nonNull(response.getData())) {
                return response.getData().getRefundStatus();
            }
            log.error("退款单状态查询失败 outRefundNo : {} response : {}",
                    outRefundNo, JSON.toJSONString(response));
        } catch (Exception e) {
            log.error("退款单状态查询异常 outRefundNo : {}", outRefundNo, e);
        }
        return null;
    }

    /**
     * 取本次退款单号：优先用支付服务返回的 outRefundNo，
     * 缺失时退回自己传的幂等键（两者在 pay-service 里是同一个值，渠道按它幂等）。
     */
    private String resolveOutRefundNo(ApiResponse<String> response, RefundDto refundDto) {
        if (Objects.nonNull(response.getData()) && !response.getData().isBlank()) {
            return response.getData();
        }
        return refundDto.getRefundRequestId();
    }
}