package com.ticketflow.enums;

/**
 * 支付渠道枚举。当前仅支持支付宝。
 * 取值: ALIPAY(支付宝)
 */
public enum PayChannel {
    /**
     * 支付渠道
     * */
    ALIPAY(1,"alipay","支付宝"),
    ;

    private final Integer code;

    private final String value;

    private final String msg;

    PayChannel(Integer code, String value, String msg) {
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
        for (PayChannel re : PayChannel.values()) {
            if (re.code.intValue() == code.intValue()) {
                return re.msg;
            }
        }
        return "";
    }

    public static PayChannel getRc(Integer code) {
        // code 为空时直接返回 null：这个方法会被“订单上可能没存渠道”的场景调到，
        // 不能用 code.intValue() 比较：传 null 会 NPE，而本方法会被「订单上可能没存渠道」的场景调到
        if (code == null) {
            return null;
        }
        for (PayChannel re : PayChannel.values()) {
            if (re.code.intValue() == code.intValue()) {
                return re;
            }
        }
        return null;
    }

    /**
     * 按渠道值（如 alipay / wx）查枚举。
     * 前端传的是 value（见 OrderService#getPayDto 里的判断），而订单表里存的是 code。
     */
    public static PayChannel getByValue(String value) {
        if (value == null) {
            return null;
        }
        for (PayChannel re : PayChannel.values()) {
            if (re.value.equals(value)) {
                return re;
            }
        }
        return null;
    }
}
