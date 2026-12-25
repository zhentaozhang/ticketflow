package com.ticketflow.order.service.enums;

/**
 * 退票申请状态。
 */
public enum RefundApplyStatus {

    PENDING(1, "待审核"),
    REFUNDING(2, "退款中"),
    SUCCESS(3, "已退款"),
    REJECTED(4, "已拒绝"),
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
