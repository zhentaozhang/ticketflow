package com.ticketflow.pay;

import lombok.Data;

/**
 * 退款结果。封装退款操作的执行结果。
 * <p>
 * {@code unknown} 表示"渠道没有给出可判定的结果"（网络异常、系统繁忙、返回体缺少状态）。
 * 这类结果既不能当成功（钱可能没退），也不能当失败（钱可能已经退了），只能保持原状态继续查。
 */
@Data
public class RefundResult {

    private final boolean success;

    private final String body;

    private final String message;

    /**
     * 退款状态：1 渠道已受理处理中，2 已退款成功
     */
    private final Integer refundStatus;

    /**
     * 是否为"未知"结果：调用方必须保持退款单原状态，交给确认任务继续查询。
     */
    private final boolean unknown;

    public RefundResult(boolean success, String body, String message, Integer refundStatus) {
        this(success, body, message, refundStatus, false);
    }

    public RefundResult(boolean success, String body, String message, Integer refundStatus, boolean unknown) {
        this.success = success;
        this.body = body;
        this.message = message;
        this.refundStatus = refundStatus;
        this.unknown = unknown;
    }

    /**
     * 渠道结果不可判定：网络/系统错误或返回体缺少状态。
     */
    public static RefundResult unknown(String body, String message) {
        return new RefundResult(false, body, message, null, true);
    }
}
