package com.ticketflow.enums;

import java.util.Objects;

/**
 * 余票操作记录类型。定义余票变更的三种操作（REDUCE 扣减 / CHANGE_STATUS 改变状态 / INCREASE 增加）。
 * <p>
 * <b>码值为什么是 1/2/3 而不是 -1/0/1</b>：这一列落库到 {@code d_order_ticket_user_record.record_type_code}。
 * 负值与 0 在 MySQL 索引、范围查询和跨语言（JS 的 falsy 判断、Go 的零值语义）里都是坑，
 * 且原值里 {@code CHANGE_STATUS(0)} 恰好是 Java 的 int 默认值——写入时一旦漏赋值就会被误读成
 * 「改变状态」，这是一条静默错分类路径。统一从 1 起编，与其它状态枚举一致。
 * <p>
 * <b>补偿顺序</b>：{@code OrderTaskService} 按 {@link #getReplayOrder()} 排序
 * （扣减 → 改状态 → 增加）。这个顺序是业务流程属性，与 {@link #code} 无关；
 * 上一轮把 code 从 -1/0/1 改成 1/2/3 时之所以没出错，是因为"新值恰好保持相对大小"，
 * 而那种约定不该成为正确性的前提。
 * <p>
 * 1/2/3 只存在于原始 DDL（{@code sql/cloud/ticketflow_order_*.sql}），当前库没有存量 -1/0/1 的行需要改写。
 */
public enum RecordType {
    /**
     * 扣减余票
     */
    REDUCE(1,"reduce","扣减余票", 1),

    /**
     * 改变状态
     */
    CHANGE_STATUS(2,"changeStatus","改变状态", 2),

    /**
     * 增加余票
     */
    INCREASE(3,"increase","增加余票", 3),

    ;

    private final Integer code;

    private final String value;

    private final String msg;

    /**
     * 对账补偿时的重放顺序（小者先）。
     * <p>
     * <b>为什么单独一个字段，而不是直接用 {@link #code}</b>：补偿顺序是业务流程属性
     * （先扣减、再改状态、最后增加），而 code 是落库标识。两者目前恰好同序只是巧合——
     * 上一轮把 code 从 -1/0/1 改成 1/2/3 时，靠的是"新值保持相对大小"才没弄错顺序。
     * 那种"改值时记得别打乱顺序"的约定是隐性知识，换个人加新类型就会踩。
     * 现在顺序是显式声明，和 code 怎么变无关。
     */
    private final int replayOrder;

    RecordType(Integer code, String value, String msg, int replayOrder) {
        this.code = code;
        this.value = value;
        this.msg = msg;
        this.replayOrder = replayOrder;
    }

    public int getReplayOrder() {
        return replayOrder;
    }

    /**
     * 按 value 字符串取重放顺序。未知 value 排到最后（{@link Integer#MAX_VALUE}），
     * 不静默当成某个已知类型。
     */
    public static int replayOrderOf(String value) {
        for (RecordType re : RecordType.values()) {
            if (Objects.equals(re.value, value)) {
                return re.replayOrder;
            }
        }
        return Integer.MAX_VALUE;
    }

    public Integer getCode() {
        return code;
    }

    public String getMsg() {
        return this.msg == null ? "" : this.msg;
    }

    public String getValue() {
        return value;
    }

    public static String getMsg(Integer code) {
        if (code == null) {
            return "";
        }
        for (RecordType re : RecordType.values()) {
            if (re.code.intValue() == code.intValue()) {
                return re.msg;
            }
        }
        return "";
    }

    public static RecordType getRecordType(Integer code) {
        if (code == null) {
            return null;
        }
        for (RecordType re : RecordType.values()) {
            if (re.code.intValue() == code.intValue()) {
                return re;
            }
        }
        return null;
    }

    public static Integer getCodeByValue(String value) {
        for (RecordType re : RecordType.values()) {
            if (Objects.equals(re.value, value)) {
                return re.code;
            }
        }
        return Integer.MIN_VALUE;
    }

    /**
     * 从码值取 value 字符串。
     * <p>
     * 存在的意义是让"写入时同时要落 code 与 value"这件事只有一处派生，
     * 而不是每个写入点各写一次 {@code RecordType.XXX.getValue()}。
     * 两列（{@code record_type_code} 与 {@code record_type_value}）是同一概念的两个表示，
     * {@code code} 是权威，{@code value} 只是 Redis hash field 的可读前缀（需与 Lua 的
     * {@code KEYS[5]} / {@code KEYS[7]} 保持同一字符串）。
     * <p>
     * 传 null 或未知码返回 {@code null}：调用方必须显式处理，不要静默当成某个类型。
     */
    public static String getValueByCode(Integer code) {
        RecordType type = getRecordType(code);
        return type == null ? null : type.value;
    }
}