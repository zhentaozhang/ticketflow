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
 * <b>排序依赖</b>：{@code OrderTaskService} 用 {@code Comparator.comparingInt} 按
 * {@link #getCodeByValue(String)} 排序补偿顺序（原始顺序是 reduce → changeStatus → increase）。
 * 新码值 1/2/3 保持同样的相对大小，排序结果不变；且原顺序本身就是「时间顺序」，
 * 与数值大小一致只是巧合——排序语义应看链路顺序，不要新增依赖数值大小的逻辑。
 * <p>
 * 1/2/3 只存在于原始 DDL（{@code sql/cloud/ticketflow_order_*.sql}），当前库没有存量 -1/0/1 的行需要改写。
 */
public enum RecordType {
    /**
     * 记录类型
     * */
    REDUCE(1,"reduce","扣减余票"),

    CHANGE_STATUS(2,"changeStatus","改变状态"),

    INCREASE(3,"increase","增加余票"),

    ;

    private final Integer code;

    private final String value;

    private final String msg;

    RecordType(Integer code, String value, String msg) {
        this.code = code;
        this.value = value;
        this.msg = msg;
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