package com.ticketflow.concurrency;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SingleFlight 单飞合并测试：并发同 key 只执行一次加载、异常原样传播、超时行为。
 */
class SingleFlightTest {

    @Test
    @DisplayName("单线程顺序执行：正常返回结果")
    void testSingleThreadExecution() {
        SingleFlight singleFlight = new SingleFlight();
        AtomicInteger callCount = new AtomicInteger(0);

        String result = singleFlight.execute("key1", () -> {
            callCount.incrementAndGet();
            return "value1";
        });

        assertEquals("value1", result);
        assertEquals(1, callCount.get());

        // 执行完后再次调用应重新触发
        String result2 = singleFlight.execute("key1", () -> {
            callCount.incrementAndGet();
            return "value2";
        });

        assertEquals("value2", result2);
        assertEquals(2, callCount.get());
    }

    @Test
    @DisplayName("多线程并发击穿保护：20 个并发线程请求同一 key，loader 严格只被调用 1 次")
    void testConcurrentExecutionSingleFlight() throws Exception {
        SingleFlight singleFlight = new SingleFlight();
        AtomicInteger callCount = new AtomicInteger(0);
        int threadCount = 20;

        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch readyLatch = new CountDownLatch(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);

        List<Future<String>> futures = new ArrayList<>();

        for (int i = 0; i < threadCount; i++) {
            futures.add(executor.submit(() -> {
                readyLatch.countDown();
                // 确保所有线程同时开跑
                startLatch.await();
                return singleFlight.execute("hotKey", () -> {
                    callCount.incrementAndGet();
                    // 模拟慢速加载（如查 DB）耗时 100ms
                    Thread.sleep(100);
                    return "hotValue";
                });
            }));
        }

        readyLatch.await();
        startLatch.countDown();

        for (Future<String> future : futures) {
            assertEquals("hotValue", future.get(3, TimeUnit.SECONDS));
        }

        // 核心断言：20 个并发请求，loader 仅执行 1 次！
        assertEquals(1, callCount.get());
        executor.shutdown();
    }

    @Test
    @DisplayName("异常传播：loader 抛出业务异常，所有等待线程精准解包收到原始业务异常")
    void testExceptionPropagation() throws Exception {
        SingleFlight singleFlight = new SingleFlight();
        int threadCount = 10;

        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch readyLatch = new CountDownLatch(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);

        List<Future<?>> futures = new ArrayList<>();
        List<Throwable> exceptions = Collections.synchronizedList(new ArrayList<>());

        for (int i = 0; i < threadCount; i++) {
            futures.add(executor.submit(() -> {
                try {
                    readyLatch.countDown();
                    startLatch.await();
                    singleFlight.execute("errKey", () -> {
                        Thread.sleep(50);
                        throw new IllegalStateException("biz load failed");
                    });
                } catch (Throwable t) {
                    exceptions.add(t);
                }
            }));
        }

        readyLatch.await();
        startLatch.countDown();

        for (Future<?> future : futures) {
            future.get(3, TimeUnit.SECONDS);
        }

        assertEquals(threadCount, exceptions.size());
        for (Throwable t : exceptions) {
            assertTrue(t instanceof IllegalStateException);
            assertEquals("biz load failed", t.getMessage());
        }
        executor.shutdown();
    }

    @Test
    @DisplayName("超时测试：带超时的 execute 在等待超时后抛出 RuntimeException")
    void testTimeout() {
        SingleFlight singleFlight = new SingleFlight();
        ExecutorService executor = Executors.newSingleThreadExecutor();

        // 启动一个长耗时 loader 模拟被占用的 key
        CountDownLatch started = new CountDownLatch(1);
        executor.submit(() -> singleFlight.execute("slowKey", () -> {
            started.countDown();
            Thread.sleep(1000);
            return "done";
        }));

        try {
            started.await();
            // 在另一个线程尝试获取，超时时间设置为 50ms
            RuntimeException ex = assertThrows(RuntimeException.class, () ->
                    singleFlight.execute("slowKey", 50, TimeUnit.MILLISECONDS, () -> "other"));
            assertTrue(ex.getMessage().contains("timed out"));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            executor.shutdownNow();
        }
    }
}
