package com.ticketflow.order.service.enums;

/**
 * 单笔支付对账的结果。用于定时对账任务分流处理（更新对账状态 + 打指标）。
 * <p>
 * 仅 order-service 的对账任务产出与消费。
 */
public enum PaymentReconcileResult {

    /** 这笔从没发起过支付（订单上没有渠道），没有可对的内容 */
    NO_CHANNEL,

    /** 渠道没收到钱：正常情况（取消的订单里绝大多数都是这样），无需处理 */
    NOT_PAID,

    /** 渠道收了钱、本地订单已取消 → 已退款成功 */
    REFUNDED,

    /** 渠道收了钱，但退款失败：需要下一轮重试 / 人工介入 */
    REFUND_FAILED,

    /**
     * 账单已在退款中（{@code PayBillStatus.REFUNDING}）：钱正在退，不属于「没收到钱」。
     * <p>
     * 必须与 {@link #NOT_PAID} 区分：混在一起会让对账反复对同一笔在途退款重新发起退款，
     * 「在途」与「未支付」在账面上完全一样——这正是加 REFUNDING 状态要解决的问题。
     * <p>
     * 归为「已处理」：在途不是异常，确认任务自会收敛，对账不必再盯它。
     */
    REFUNDING,

    /** 查渠道这一步就失败了（渠道不可用、超时）：下一轮重试 */
    CHECK_FAILED;

    /** 是否已经处理完毕（可以标记为“对账完成”，不必再核对） */
    public boolean isSettled() {
        return this == NO_CHANNEL || this == NOT_PAID || this == REFUNDED || this == REFUNDING;
    }
}