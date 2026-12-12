package com.ticketflow.enums;

/**
 * 退款单状态。
 *
 * <p>为什么要在"处理中/成功/失败"之外再造一个"受理待确认"：
 * 渠道退款调用可能已经发出去了，但我们没拿到结果（超时、进程崩溃、落库失败）。
 * 这种"钱可能已经动了、我们却不知道结果"的状态必须与"还没开始退款"、
 * "渠道明确说失败"区分开——它既不能当成功把订单置成已退单（钱可能没到账），
 * 也不能当失败直接放弃（钱可能已经退给用户）。受理态的唯一出口是<b>主动查渠道</b>确认。
 *
 * <p><b>为什么受理态从 0 改成 4</b>：这一列落库到 {@code d_refund_bill.refund_status}，
 * 而 0 与 Java int 默认值同形，也与 SQL 里 {@code DEFAULT} 之外的"未赋值"无法区分；
 * 更实际的问题是 DDL 默认值是 1（处理中），一旦某条写入漏赋值，一行"从未发起过退款"的记录
 * 会被静默读成"退款处理中"，退款确认任务就会永远去查一个不存在的渠道单。
 * 改成 4 后与既有 1/2/3 不冲突，且 {@code 0} 变成一个明显非法的值（读到了说明有写入漏赋值）。
 * 该取值只存在于原始 DDL（{@code sql/cloud/ticketflow_pay_*.sql}），当前库没有存量行需要改写。
 */
public enum RefundStatus {

    /**
     * 已受理，渠道结果未知（调用已发出但没拿到结果）
     */
    REFUND_ACCEPT(4, "退款受理待确认"),

    /**
     * 渠道已受理，退款处理中
     */
    REFUND_PROCESSING(1, "退款处理中"),

    /**
     * 渠道确认退款成功（钱已退给用户）
     */
    REFUND_SUCCESS(2, "已退款"),

    /**
     * 渠道明确退款失败/关闭（未退款）
     */
    REFUND_FAIL(3, "退款失败");

    private final Integer code;

    private final String msg;

    RefundStatus(Integer code, String msg) {
        this.code = code;
        this.msg = msg;
    }

    public Integer getCode() {
        return code;
    }

    public String getMsg() {
        return msg == null ? "" : msg;
    }

    public static RefundStatus getRc(Integer code) {
        if (code == null) {
            return null;
        }
        for (RefundStatus status : values()) {
            if (status.code.intValue() == code.intValue()) {
                return status;
            }
        }
        return null;
    }
}