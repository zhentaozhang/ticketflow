package com.ticketflow.threadpool;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * 线程池指标埋点。为通过 {@link ThreadPoolFactory} 创建的每一个池统一暴露
 * core/max/pool 大小、活跃线程数、队列长度、已完成任务数，tag 用 {@code pool=<name>} 区分。
 * <p>
 * registry 为空时静默跳过（某些框架内部池、无 actuator 的上下文），不阻塞池的创建。
 */
public final class ThreadPoolMetrics {

    private static final String PREFIX = "ticketflow_thread_pool_";

    private ThreadPoolMetrics() {
    }

    /**
     * 为线程池注册 core/max/pool 大小、活跃线程数、队列长度与已完成任务数指标。
     *
     * @param pool     线程池，null 时跳过
     * @param name     池名（指标 tag pool）
     * @param registry 指标注册表，null 时跳过
     */
    public static void register(ThreadPoolExecutor pool, String name, MeterRegistry registry) {
        if (registry == null || pool == null) {
            return;
        }
        Tags tags = Tags.of("pool", name);
        registry.gauge(PREFIX + "core_pool_size", tags, pool, ThreadPoolExecutor::getCorePoolSize);
        registry.gauge(PREFIX + "max_pool_size", tags, pool, ThreadPoolExecutor::getMaximumPoolSize);
        registry.gauge(PREFIX + "pool_size", tags, pool, ThreadPoolExecutor::getPoolSize);
        registry.gauge(PREFIX + "active_count", tags, pool, ThreadPoolExecutor::getActiveCount);
        registry.gauge(PREFIX + "queue_size", tags, pool, p -> p.getQueue().size());
        registry.gauge(PREFIX + "completed_tasks", tags, pool, ThreadPoolExecutor::getCompletedTaskCount);
    }
}
