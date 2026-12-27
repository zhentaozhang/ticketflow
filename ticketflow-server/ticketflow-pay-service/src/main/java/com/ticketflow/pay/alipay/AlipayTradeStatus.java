package com.ticketflow.pay.alipay;

/**
 * 支付宝交易状态。映射支付宝异步通知中的交易状态码。
 * 取值: WAIT_BUYER_PAY → TRADE_SUCCESS → TRADE_FINISHED / TRADE_CLOSED
 * <p>
 * 仅 pay-service 的支付宝渠道使用；消费方只读 {@link #getValue()}，
 * 与渠道协议字符串一一对应，不做本地码值映射。
 */
public enum AlipayTradeStatus {

    /** 等待买家付款。 */
    WAIT_BUYER_PAY("WAIT_BUYER_PAY"),

    /** 交易关闭（未支付超时关闭或全额退款后关闭）。 */
    TRADE_CLOSED("TRADE_CLOSED"),

    /** 交易成功（支付成功；可继续退款）。 */
    TRADE_SUCCESS("TRADE_SUCCESS"),

    /** 交易结束（不可退款）。 */
    TRADE_FINISHED("TRADE_FINISHED");

    private final String value;

    AlipayTradeStatus(String value) {
        this.value = value;
    }

    public String getValue() {
        return value;
    }
}
