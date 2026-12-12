package com.ticketflow.service;

import com.ticketflow.observability.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 提交后派发的两种语义：guaranteed 池满退回同步，best-effort 池满直接丢弃。
 * <p>
 * 这条差异是本类存在的理由：两类工作的失败后果不同，用同一套「池满即同步」处理，
 * 等于在积压时刻把 Feign 调用和 DB 写搬回 Tomcat 回调线程——正是异步化要避免的事。
 */
class AsyncPostCommitWorkDispatcherTest {

    private static final Consumer<Runnable> ACCEPT = Runnable::run;
    private static final Consumer<Runnable> REJECT = work -> {
        throw new RejectedExecutionException("pool saturated");
    };

    @Test
    @DisplayName("guaranteed 被拒绝时同步执行，并记 sync_fallback")
    void guaranteedFallsBackToCallerThread() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AsyncPostCommitWorkDispatcher dispatcher = new AsyncPostCommitWorkDispatcher(registry, REJECT);
        AtomicBoolean ran = new AtomicBoolean();

        dispatcher.dispatchGuaranteed(() -> ran.set(true));

        assertTrue(ran.get(), "guaranteed 语义下池满必须退回调用线程执行，不能丢");
        assertEquals(1.0, registry.counter(Metrics.POST_COMMIT_DISPATCH_TOTAL,
                Metrics.RESULT, Metrics.RESULT_SYNC_FALLBACK).count());
    }

    @Test
    @DisplayName("best-effort 被拒绝时直接丢弃，并记 rejected")
    void bestEffortDropsOnRejection() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AsyncPostCommitWorkDispatcher dispatcher = new AsyncPostCommitWorkDispatcher(registry, REJECT);
        AtomicBoolean ran = new AtomicBoolean();

        dispatcher.dispatchBestEffort(() -> ran.set(true));

        assertFalse(ran.get(), "best-effort 语义下池满必须丢弃，绝不能在回调线程上跑 DB 写");
        assertEquals(1.0, registry.counter(Metrics.POST_COMMIT_DISPATCH_TOTAL,
                Metrics.RESULT, Metrics.RESULT_REJECTED).count());
    }

    @Test
    @DisplayName("入池成功时两种语义都记 dispatched")
    void acceptedCountsDispatched() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AsyncPostCommitWorkDispatcher dispatcher = new AsyncPostCommitWorkDispatcher(registry, ACCEPT);

        dispatcher.dispatchGuaranteed(() -> { });
        dispatcher.dispatchBestEffort(() -> { });

        assertEquals(2.0, registry.counter(Metrics.POST_COMMIT_DISPATCH_TOTAL,
                Metrics.RESULT, Metrics.RESULT_DISPATCHED).count());
    }
}
