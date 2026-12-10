package com.ticketflow.service.enums;

/**
 * d_order_lock_record.lock_status 的取值。
 */
public enum OrderLockStatus {

    LOCKED(1),
    RELEASED(2),
    SOLD(3);

    private final int code;

    OrderLockStatus(int code) {
        this.code = code;
    }

    public int getCode() {
        return code;
    }
}
