package com.ticketflow.user.service;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 请求计数器测试：阈值内放行，超限后同窗口持续拒绝、窗口过期后重置。
 */
class RequestCounterTest {

    @Test
    void onRequestShouldAllowRequestsBelowThreshold() {
        RequestCounter counter = new RequestCounter();
        ReflectionTestUtils.setField(counter, "maxRequestsPerSecond", 1000);

        assertFalse(counter.onRequest());
    }

    @Test
    void onRequestShouldKeepRejectingWithinSameWindowAndResetAfterWindowExpires() {
        RequestCounter counter = new RequestCounter();
        ReflectionTestUtils.setField(counter, "maxRequestsPerSecond", 1);

        // 第 1 次未超限，同一秒内第 2、3 次均持续超限拒绝
        assertFalse(counter.onRequest());
        assertTrue(counter.onRequest());
        assertTrue(counter.onRequest());

        // 模拟窗口过期（推进 1 秒前），下一秒恢复放行
        java.util.concurrent.atomic.AtomicLong lastResetTime =
                (java.util.concurrent.atomic.AtomicLong) ReflectionTestUtils.getField(counter, "lastResetTime");
        lastResetTime.set(System.currentTimeMillis() - 1001L);
        assertFalse(counter.onRequest());
    }
}
