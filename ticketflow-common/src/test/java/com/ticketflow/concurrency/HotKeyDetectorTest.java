package com.ticketflow.concurrency;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HotKeyDetectorTest {

    @Test
    @DisplayName("常规访问：未达阈值判定为非热点")
    void testNormalAccessBelowThreshold() {
        // 窗口 1000ms，5 桶，阈值 10
        HotKeyDetector detector = new HotKeyDetector(1000L, 5, 10L);

        for (int i = 0; i < 9; i++) {
            assertFalse(detector.recordAndCheck("key1"));
        }
        assertFalse(detector.isHot("key1"));
    }

    @Test
    @DisplayName("突发流量：达到阈值自动打标为热点")
    void testHotKeyTrigger() {
        HotKeyDetector detector = new HotKeyDetector(1000L, 5, 10L);

        for (int i = 0; i < 9; i++) {
            detector.recordAndCheck("key1");
        }
        // 第 10 次访问达到阈值
        boolean isHot = detector.recordAndCheck("key1");
        assertTrue(isHot);
        assertTrue(detector.isHot("key1"));
    }

    @Test
    @DisplayName("滑动窗口过期：时间推移后自动平滑降温")
    void testSlidingWindowCoolDown() throws InterruptedException {
        // 窗口 200ms，4 桶 (每个桶 50ms)，阈值 5
        HotKeyDetector detector = new HotKeyDetector(200L, 4, 5L);

        // 瞬间访问 5 次成为热点
        detector.recordAndCheck("key1", 5L);
        assertTrue(detector.isHot("key1"));

        // 休眠 250ms，超过窗口时长
        Thread.sleep(250);

        // 窗口内历史计数过期，自动降温
        assertFalse(detector.isHot("key1"));
    }

    @Test
    @DisplayName("多线程高并发累加：无锁统计准确性")
    void testConcurrentCounting() throws Exception {
        int threads = 10;
        int perThreadCount = 50;
        long threshold = 500L;

        HotKeyDetector detector = new HotKeyDetector(2000L, 5, threshold);
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch latch = new CountDownLatch(threads);

        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(executor.submit(() -> {
                for (int j = 0; j < perThreadCount; j++) {
                    detector.recordAndCheck("concurrentKey");
                }
                latch.countDown();
            }));
        }

        latch.await(3, TimeUnit.SECONDS);
        for (Future<?> f : futures) {
            f.get();
        }

        // 10 * 50 = 500 次，恰好达到阈值 500
        assertTrue(detector.isHot("concurrentKey"));
        executor.shutdown();
    }
}
