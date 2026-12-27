package com.ticketflow.enums;

/**
 * 订单状态枚举。定义订单从创建到完成的完整生命周期状态。
 * 取值: NO_PAY(未支付) → CANCEL(已取消) / PAY(已支付) → REFUND(已退单)
 */
public enum OrderStatus {
    /**
     * 未支付：订单已创建、等待支付；可迁移到 PAY 或 CANCEL。
     */
    NO_PAY(1, "未支付"),
    /**
     * 已取消：未支付订单被用户或延迟关单任务取消，座位/余票已释放。
     */
    CANCEL(2, "已取消"),
    /**
     * 已支付：支付成功、票已出；可迁移到 REFUNDING 或 REFUND。
     */
    PAY(3, "已支付"),
    /**
     * 已退单：退款完成，订单终态。
     */
    REFUND(4, "已退单"),
    /**
     * 退款中：已审核通过、已向渠道发起退款，但尚未确认到账。
     * 新增而非复用 PAY：退款在途必须有独立状态，否则"发起退款"和"还没退"无法区分，
     * 重复申请与重复退款都拦不住。
     */
    REFUNDING(5, "退款中"),
    ;

    private final Integer code;

    private final String msg;

    OrderStatus(Integer code, String msg) {
        this.code = code;
        this.msg = msg;
    }

    public Integer getCode() {
        return code;
    }

    public String getMsg() {
        return this.msg == null ? "" : this.msg;
    }

    public static String getMsg(Integer code) {
        if (code == null) {
            // 列可能为 NULL（未赋值/历史数据），调用方不应因此 NPE
            return "";
        }
        for (OrderStatus re : OrderStatus.values()) {
            if (re.code.intValue() == code.intValue()) {
                return re.msg;
            }
        }
        return "";
    }

    public static OrderStatus getRc(Integer code) {
        for (OrderStatus re : OrderStatus.values()) {
            if (re.code.intValue() == code.intValue()) {
                return re;
            }
        }
        return null;
    }
}