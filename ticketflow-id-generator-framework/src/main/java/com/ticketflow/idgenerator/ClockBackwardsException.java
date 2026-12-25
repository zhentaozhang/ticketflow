package com.ticketflow.idgenerator;

/**
 * 雪花算法时钟回拨异常。
 * <p>
 * 携带回拨毫秒数 {@link #getOffsetMillis()}，便于上层区分“可重试的瞬时时钟抖动”与其他系统异常。
 */
public class ClockBackwardsException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final long offsetMillis;

    public ClockBackwardsException(long offsetMillis) {
        super(String.format("Clock moved backwards. Refusing to generate id for %d milliseconds", offsetMillis));
        this.offsetMillis = offsetMillis;
    }

    public long getOffsetMillis() {
        return offsetMillis;
    }
}
