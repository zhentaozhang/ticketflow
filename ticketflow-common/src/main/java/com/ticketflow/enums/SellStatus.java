package com.ticketflow.enums;

/**
 * 座位售卖状态枚举。定义座位的售卖生命周期。
 * 取值: NO_SOLD(未售卖) → LOCK(锁定) → SOLD(已售卖)
 */
public enum SellStatus {
    /**
     * 售卖状态
     * */
    NO_SOLD(1,"未售卖"),
    LOCK(2,"锁定"),
    SOLD(3,"已售卖"),
    ;

    private final Integer code;

    private final String msg;

    SellStatus(Integer code, String msg) {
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
            // 列可能为 NULL（如座位尚未初始化状态），调用方不应因此 NPE
            return "";
        }
        for (SellStatus re : SellStatus.values()) {
            if (re.code.intValue() == code.intValue()) {
                return re.msg;
            }
        }
        return "";
    }

    public static SellStatus getRc(Integer code) {
        if (code == null) {
            return null;
        }
        for (SellStatus re : SellStatus.values()) {
            if (re.code.intValue() == code.intValue()) {
                return re;
            }
        }
        return null;
    }
}