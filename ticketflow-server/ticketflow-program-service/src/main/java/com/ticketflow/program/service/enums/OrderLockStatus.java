package com.ticketflow.program.service.enums;

/**
 * {@code d_order_lock_record.lock_status} 的取值：一笔订单对一批座位的锁定凭据状态。
 * <p>
 * <b>为什么码值从 11 起</b>：本枚举与 {@code SellStatus}（{@code d_seat.sell_status}）
 * 描述的是同一笔订单下的同一批座位，但两张表在 1/2 上的编号<b>相反</b>
 * （SellStatus 1=未售卖、2=锁定；本枚举 LOCKED/RELEASED/SOLD 取 11/12/13）。
 * 两者都是 int，编译器不会拦住 {@code sellStatus == lockStatus} 这种比较，
 * 而它算出来的结果看起来还"有值"。两组取值集合互不相交后，
 * 一旦有人跨枚举比较，得到的必然是任何常量都不匹配的值，
 * 而不是一个"刚好等于另一个枚举的某个状态"的数。
 * <p>
 * 码值顺序 LOCKED(11) → RELEASED(12) → SOLD(13) 与语义顺序一致
 * （全仓无按 lock_status 排序的代码）。
 * <p>
 * 取值判断一律走 {@link #getRc(Integer)} 或枚举常量，不要写数字。
 */
public enum OrderLockStatus {

    /**
     * 座位已被本订单锁定（凭据有效）。
     */
    LOCKED(11, "已锁定"),

    /**
     * 座位已释放（本订单取消或退款，座位回到未售）。
     */
    RELEASED(12, "已释放"),

    /**
     * 座位已售出（本订单已支付）。
     */
    SOLD(13, "已售出");

    private final Integer code;

    private final String msg;

    OrderLockStatus(Integer code, String msg) {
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
            // 列可能为 NULL，调用方不应因此 NPE
            return "";
        }
        for (OrderLockStatus status : OrderLockStatus.values()) {
            if (status.code.intValue() == code.intValue()) {
                return status.msg;
            }
        }
        return "";
    }

    public static OrderLockStatus getRc(Integer code) {
        if (code == null) {
            return null;
        }
        for (OrderLockStatus status : OrderLockStatus.values()) {
            if (status.code.intValue() == code.intValue()) {
                return status;
            }
        }
        return null;
    }
}
