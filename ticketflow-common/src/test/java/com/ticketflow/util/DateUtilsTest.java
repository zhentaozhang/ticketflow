package com.ticketflow.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DateUtils.now() 精度对齐到秒，且不受 JVM 默认时区影响（内部用 epoch 毫秒截断）。
 */
class DateUtilsTest {

    private static final long SECOND_MILLIS = 1000L;

    @Test
    void now_returnsCurrentInstantAlignedToSecond() {
        long expected = (System.currentTimeMillis() / SECOND_MILLIS) * SECOND_MILLIS;

        long actual = DateUtils.now().getTime();

        assertTrue(actual % SECOND_MILLIS == 0, "now() 必须对齐到整秒");
        assertTrue(Math.abs(actual - expected) < 1500L, "now() 偏离当前时刻 " + (actual - expected) + "ms");
    }
}