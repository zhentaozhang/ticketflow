package com.ticketflow.order.enums;

/**
 * 对账状态枚举。定义订单/流水与支付系统的对账结果状态。
 * 取值: 未对账(1) → 对账完成无问题(2) / 对账完成有问题(4) → 问题已处理完毕(3)
 * <p>
 * <b>为什么「有问题」是 4 而不是 -1</b>：这一列落库到
 * {@code d_order.reconciliation_status}、{@code d_order.pay_reconciliation_status}、
 * {@code d_order_ticket_user_record.reconciliation_status} 以及 customize 的消息表，
 * 其中多处带索引（如 {@code d_order_pay_reconcile_IDX}、{@code idx_order_ticket_user_record_order_reconcile}、
 * {@code d_message_producer_record_retry_IDX}）。负数在 MySQL 索引范围扫描、跨语言序列化与
 * 「取默认值/未赋值」的判断里都是坑：{@code -1} 与「字段缺失」在某些下游语言里无法区分。
 * <p>
 * <b>为什么是 4 不是 0</b>：{@code 0} 是 Java {@code Integer} 之外的 int 默认值语义来源，
 * 而这一列在甘特图/报表里大量「按数值升序」展示。保留 1/2/3 的既有相对顺序，
 * 把「有问题」追加到 4，存量 1/2/3 的行**无需迁移**。
 * <p>
 * 4 这个取值只出现在原始 DDL（{@code sql/cloud/ticketflow_order_*.sql}、{@code ticketflow_customize.sql}），
 * 当前库不存在存量 -1 的行。
 * 取值语义与顺序无关，判断一律走 {@link #getRc(Integer)} 或枚举常量，不要写数字。
 */
public enum ReconciliationStatus {
    /** 未对账。 */
    RECONCILIATION_NO(1, "未对账"),
    /** 对账完成，无差异。 */
    RECONCILIATION_SUCCESS(2, "对账完成没有问题"),
    /** 对账发现的差异已人工处理完毕。 */
    RECONCILIATION_FINISH(3, "对账有问题处理完毕"),
    /** 对账完成但存在差异，需人工关注（{@link #needsAttention()} 为 true）。 */
    RECONCILIATION_FAIL(4, "对账完成有问题");

    private final Integer code;

    private final String msg;

    ReconciliationStatus(Integer code, String msg) {
        this.code = code;
        this.msg = msg;
    }

    public Integer getCode() {
        return this.code;
    }

    public String getMsg() {
        return this.msg == null ? "" : this.msg;
    }

    /**
     * 是否为「需要人工关注」的对账结果（对账发现有差异，且尚未处理完毕）。
     */
    public boolean needsAttention() {
        return this == RECONCILIATION_FAIL;
    }

    public static String getMsg(Integer code) {
        if (code == null) {
            return "";
        }
        for (ReconciliationStatus re : ReconciliationStatus.values()) {
            if (re.code.intValue() == code.intValue()) {
                return re.msg;
            }
        }
        return "";
    }

    public static ReconciliationStatus getRc(Integer code) {
        if (code == null) {
            return null;
        }
        for (ReconciliationStatus re : ReconciliationStatus.values()) {
            if (re.code.intValue() == code.intValue()) {
                return re;
            }
        }
        return null;
    }
}
