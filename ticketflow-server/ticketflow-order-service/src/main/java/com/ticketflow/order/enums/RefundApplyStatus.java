package com.ticketflow.order.enums;

/**
 * 退票申请状态。
 */
public enum RefundApplyStatus {

    /** 待审核：用户已提交退款申请，等待管理端审核。 */
    PENDING(1, "待审核"),
    /** 退款中：审核通过、已向渠道发起退款，尚未确认到账。 */
    REFUNDING(2, "退款中"),
    /** 已退款：渠道确认退款到账，终态。 */
    SUCCESS(3, "已退款"),
    /** 已拒绝：审核未通过，终态。 */
    REJECTED(4, "已拒绝"),
    /** 退款失败：渠道明确拒绝退款，终态。 */
    FAILED(5, "退款失败"),
    ;

    private final Integer code;
    private final String msg;

    RefundApplyStatus(Integer code, String msg) {
        this.code = code;
        this.msg = msg;
    }

    public Integer getCode() {
        return code;
    }

    public String getMsg() {
        return msg;
    }

    public static RefundApplyStatus getRc(Integer code) {
        for (RefundApplyStatus status : values()) {
            if (status.code.equals(code)) {
                return status;
            }
        }
        return null;
    }
}
