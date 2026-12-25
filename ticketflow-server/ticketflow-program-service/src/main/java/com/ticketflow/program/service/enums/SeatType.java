package com.ticketflow.program.service.enums;

/**
 * 座位类型枚举。定义座位的种类划分。
 * 当前仅支持: GENERAL(通用座位)
 * 可扩展: VIP, 情侣座, 无障碍座 等
 * <p>
 * 仅 program-service 消费；只有一个取值，所以只保留「码值 → 展示名」这一条查找路径。
 */
public enum SeatType {

    GENERAL(1, "通用座位");

    private final Integer code;

    private final String msg;

    SeatType(Integer code, String msg) {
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
     * 按码值取展示名，未知码值返回空串（前端按空串隐藏该列）。
     */
    public static String getMsg(Integer code) {
        for (SeatType seatType : SeatType.values()) {
            if (seatType.code.intValue() == code.intValue()) {
                return seatType.msg;
            }
        }
        return "";
    }
}
