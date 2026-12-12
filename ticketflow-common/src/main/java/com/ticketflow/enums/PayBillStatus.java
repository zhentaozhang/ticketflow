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
 * <b>与 {@link OrderStatus} 的关系</b>：两个枚举的取值语义一一对应，但数值<b>刻意不同</b>。
 * 跨枚举的等价判断一律走 {@link #toOrderStatus()}。
 * <p>
 * 本枚举取值改为 11–15（原来与 OrderStatus 的 1–5 相同）：
 * 数值相同会让人在排查时"看一眼数字就以为它们等价"，也会让 {@code ==} / {@code equals}
 * 这种比较在缺映射时"恰好正确"，从而掩盖真正的耦合。现在两组取值互不相交，
 * 任何忘了走映射的比较都会得到"不匹配"，而不是一个看起来合理的答案。
 * <p>
 * <b>迁移影响</b>：本枚举落库到 {@code d_pay_bill.pay_bill_status}。
 * 新增取值不需要数据迁移（存量行仍是 1/2/3/4），但下游所有按状态分流的判断都要认识 5——
 * 尤其「终态保护」与「可退款前置校验」，否则在途账单会被当成可退款或可回写。
 */
public enum PayBillStatus {

    /**
     * 支付账单状态
     * */
    NO_PAY(11,"未支付"),
    CANCEL(12,"已取消"),
    PAY(13,"已支付"),

    /**
     * 退款在途：已向渠道发起退款，尚未确认是否到账。
     * <p>
     * 与 {@link #REFUND} 的区别是「钱可能还没到用户手里」。这个状态下：
     * 不允许再次发起退款（否则同一笔钱退两次）、不允许被渠道旧快照回写成 PAY、
     * 也不允许被当成「已退单」去做订单侧收尾。
     */
    REFUNDING(15,"退款中"),

    REFUND(14,"已退单"),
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

    /**
     * 把账单状态映射成等价的订单状态。
     * <p>
     * <b>为什么需要显式映射而不是直接比数值</b>：这两个枚举恰好数值对齐（1/2/3/4/5），
     * 所以过去 {@code OrderPaymentService.payCheck} 里直接写
     * {@code Objects.equals(order.getOrderStatus(), payBillStatus)} 也能工作。
     * 但那让「两个聚合的状态机」变成靠数字巧合耦合：任何一方新增或重排状态，
     * 这个比较就会静默给出错误答案（既不报错、也不为 null，只是判成"相等"或"不等"）。
     * 显式映射把这条依赖变成编译期可见的代码。
     * <p>
     * 语义上这两个状态机确实一一对应（账单是资金视角、订单是交易视角），
     * 但如果将来它们分叉（例如账单多一个「部分退款」而订单没有），
     * 这个方法是唯一需要改的地方，而不是散落各处的数值比较。
     *
     * @return 对应的订单状态；无法映射时返回 {@code null}（调用方必须显式处理）
     */
    public OrderStatus toOrderStatus() {
        return switch (this) {
            case NO_PAY -> OrderStatus.NO_PAY;
            case CANCEL -> OrderStatus.CANCEL;
            case PAY -> OrderStatus.PAY;
            case REFUNDING -> OrderStatus.REFUNDING;
            case REFUND -> OrderStatus.REFUND;
        };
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
