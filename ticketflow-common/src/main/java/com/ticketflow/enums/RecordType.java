package com.ticketflow.enums;

import java.util.Objects;

/**
 * 余票操作记录类型。定义余票变更的三种操作：
 * REDUCE(-1)=扣减, CHANGE_STATUS(0)=改变状态, INCREASE(1)=增加
 */
public enum RecordType {
    /**
     * 记录类型
     * */
    REDUCE(-1,"reduce","扣减余票"),

    CHANGE_STATUS(0,"changeStatus","改变状态"),

    INCREASE(1,"increase","增加余票"),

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
        for (RecordType re : RecordType.values()) {
            if (re.code.intValue() == code.intValue()) {
                return re.msg;
            }
        }
        return "";
    }

    public static RecordType getRecordType(Integer code) {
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
}
