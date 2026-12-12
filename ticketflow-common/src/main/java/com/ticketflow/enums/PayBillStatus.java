package com.ticketflow.enums;

import java.util.Objects;

/**
 * 支付账单状态枚举。定义支付账单的生命周期状态。
 * <p>
 * 取值：NO_PAY(1) → CANCEL(2) 或 PAY(3) → REFUNDING(5) → REFUND(4)。
 * <p>
 * <b>为什么需要 REFUNDING</b>：账单原本只有「已支付」和「已退单」两个资金终态，
 * 缺了「退款在途」这一档。于是「已经向渠道发起退款、但还没确认到账」只能继续挂在 PAY，
 * 与「还没开始退」完全无法区分——重复申请拦不住（每次都能通过前置校验），
 * 对账也看不出一笔账单到底是在途还是已收妥。
 * <p>
 * <b>为什么取 5 而不是 5 以外的值</b>：
 * {@code ticketflow-server/ticketflow-order-service/src/main/java/com/ticketflow/service/OrderPaymentService.java}
 * 的 payCheck 里直接比较 {@code Objects.equals(order.getOrderStatus(), payBillStatus)}，
 * 依赖两个枚举的数值对齐（订单侧 {@link OrderStatus#REFUNDING} 也是 5）。
 * 改这个值必须同步改 OrderStatus，否则 payCheck 会把「订单退款中」误判成「账单状态已一致」。
 * <p>
 * <b>迁移影响</b>：本枚举落库到 {@code d_pay_bill.pay_bill_status}。
 * 新增取值不需要数据迁移（存量行仍是 1/2/3/4），但下游所有按状态分流的判断都要认识 5——
 * 尤其「终态保护」与「可退款前置校验」，否则在途账单会被当成可退款或可回写。
 */
public enum PayBillStatus {

    /**
     * 支付账单状态
     * */
    NO_PAY(1,"未支付"),
    CANCEL(2,"已取消"),
    PAY(3,"已支付"),

    /**
     * 退款在途：已向渠道发起退款，尚未确认是否到账。
     * <p>
     * 与 {@link #REFUND} 的区别是「钱可能还没到用户手里」。这个状态下：
     * 不允许再次发起退款（否则同一笔钱退两次）、不允许被渠道旧快照回写成 PAY、
     * 也不允许被当成「已退单」去做订单侧收尾。
     */
    REFUNDING(5,"退款中"),

    REFUND(4,"已退单"),
    ;

    private final Integer code;

    private final String msg;

    PayBillStatus(Integer code, String msg) {
        this.code = code;
        this.msg = msg;
    }

    public Integer getCode() {
        return code;
    }

    public String getMsg() {
        return this.msg == null ? "" : this.msg;
    }

    /**
     * 是否资金终态：这几个状态下账单不允许被任何业务流程改写状态。
     * <p>
     * REFUNDING 不是终态（它还要流转到 REFUND 或回退 PAY），但它同样是「不可被渠道快照覆盖」的，
     * 所以另给了 {@link #isLockedForChannelWriteback()}。
     */
    public boolean isTerminal() {
        return this == REFUND;
    }

    /**
     * 是否拒绝渠道状态回写：渠道读到的状态可能是过期快照，不能拿它覆盖本地已经推进过的资金状态。
     */
    public boolean isLockedForChannelWriteback() {
        return this == PAY || this == REFUNDING || this == REFUND || this == CANCEL;
    }

    public static String getMsg(Integer code) {
        if (code == null) {
            return "";
        }
        for (PayBillStatus re : PayBillStatus.values()) {
            if (re.code.intValue() == code.intValue()) {
                return re.msg;
            }
        }
        return "";
    }

    public static PayBillStatus getRc(Integer code) {
        if (code == null) {
            return null;
        }
        for (PayBillStatus re : PayBillStatus.values()) {
            if (Objects.equals(re.code, code)) {
                return re;
            }
        }
        return null;
    }
}
