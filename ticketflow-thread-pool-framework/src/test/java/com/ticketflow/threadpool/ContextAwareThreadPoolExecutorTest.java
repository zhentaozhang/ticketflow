package com.ticketflow.threadpool;

import com.ticketflow.threadlocal.BaseParameterHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 上下文透传线程池测试：execute/submit 透传 MDC 与 BaseParameterHolder，执行后恢复；无上下文与 null 任务行为。
 */
class ContextAwareThreadPoolExecutorTest {

    private ContextAwareThreadPoolExecutor executor;

    @BeforeEach
    void setUp() {
        MDC.clear();
        BaseParameterHolder.removeParameterMap();
        executor = new ContextAwareThreadPoolExecutor(
                2, 2, 60L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(10));
    }

    @AfterEach
    void tearDown() {
        MDC.clear();
        BaseParameterHolder.removeParameterMap();
        executor.shutdownNow();
    }

    @Test
    void execute透传MDC与BaseParameterHolder上下文并在子线程执行后恢复() throws InterruptedException {
        MDC.put("trace_id", "trace-test-123");
        MDC.put("span_id", "span-test-456");
        BaseParameterHolder.setParameter("userId", "10086");
        BaseParameterHolder.setParameter("gray", "true");

        AtomicReference<String> capturedTraceId = new AtomicReference<>();
        AtomicReference<String> capturedSpanId = new AtomicReference<>();
        AtomicReference<String> capturedUserId = new AtomicReference<>();
        AtomicReference<String> capturedGray = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);

        executor.execute(() -> {
            capturedTraceId.set(MDC.get("trace_id"));
            capturedSpanId.set(MDC.get("span_id"));
            capturedUserId.set(BaseParameterHolder.getParameter("userId"));
            capturedGray.set(BaseParameterHolder.getParameter("gray"));
            latch.countDown();
        });

        assertTrue(latch.await(3, TimeUnit.SECONDS));
        assertEquals("trace-test-123", capturedTraceId.get());
        assertEquals("span-test-456", capturedSpanId.get());
        assertEquals("10086", capturedUserId.get());
        assertEquals("true", capturedGray.get());

        // 验证主线程现场未被破坏
        assertEquals("trace-test-123", MDC.get("trace_id"));
        assertEquals("10086", BaseParameterHolder.getParameter("userId"));
    }

    @Test
    void submitCallable透传上下文并返回正确结果() throws Exception {
        MDC.put("trace_id", "trace-callable-789");
        BaseParameterHolder.setParameter("channel", "alipay");

        Future<String> future = executor.submit(() -> {
            String traceId = MDC.get("trace_id");
            String channel = BaseParameterHolder.getParameter("channel");
            return traceId + ":" + channel;
        });

        String result = future.get(3, TimeUnit.SECONDS);
        assertEquals("trace-callable-789:alipay", result);
    }

    @Test
    void submitRunnable透传上下文() throws Exception {
        MDC.put("trace_id", "trace-runnable-999");
        AtomicReference<String> capturedTraceId = new AtomicReference<>();

        Future<?> future = executor.submit((Runnable) () -> {
            capturedTraceId.set(MDC.get("trace_id"));
        });

        future.get(3, TimeUnit.SECONDS);
        assertEquals("trace-runnable-999", capturedTraceId.get());
    }

    @Test
    void 父线程无上下文时子线程保持干净且不污染() throws Exception {
        AtomicReference<String> capturedTraceId = new AtomicReference<>();
        AtomicReference<String> capturedUserId = new AtomicReference<>();

        Future<Boolean> future = executor.submit(() -> {
            capturedTraceId.set(MDC.get("trace_id"));
            capturedUserId.set(BaseParameterHolder.getParameter("userId"));
            return true;
        });

        assertTrue(future.get(3, TimeUnit.SECONDS));
        assertNull(capturedTraceId.get());
        assertNull(capturedUserId.get());
    }

    @Test
    void executeNull任务抛出NPE() {
        assertThrows(NullPointerException.class, () -> executor.execute(null));
    }

    @Test
    void submitNull任务抛出NPE() {
        assertThrows(NullPointerException.class, () -> executor.submit((Runnable) null));
    }
}
