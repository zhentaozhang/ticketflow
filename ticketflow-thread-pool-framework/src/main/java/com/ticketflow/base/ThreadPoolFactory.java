package com.ticketflow.base;

import com.ticketflow.namefactory.NamedThreadFactory;
import io.micrometer.core.instrument.MeterRegistry;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 线程池统一工厂（治理层）。
 * <p>
 * 收口项目中所有业务侧线程池的创建样板：上下文传播（{@link ContextAwareThreadPoolExecutor}）、
 * 线程命名（{@link NamedThreadFactory}）、指标埋点（{@link ThreadPoolMetrics}）、
 * 优雅停机（JVM shutdown hook 兜底）。
 * <p>
 * 提供两类语义互斥的池模板：
 * <ul>
 *   <li>{@link #bulkhead}：有界队列 + 调用方指定拒绝策略，用于「任务不许丢」的业务/对账/Feign 场景
 *       （默认 CallerRunsPolicy 形成背压）；</li>
 *   <li>{@link #singleShot}：单线程 + 不排队（SynchronousQueue），用于「上一轮没跑完就跳过本轮」
 *       的定时任务场景，拒绝策略由调用方决定（通常记 skipped 指标）。</li>
 * </ul>
 * 注意：运行时仍是「按任务隔离的多个池实例」（舱壁隔离），本工厂只统一「怎么建」，不合并池本身。
 */
public final class ThreadPoolFactory {

    private static final long BULKHEAD_KEEP_ALIVE_SECONDS = 60L;

    private ThreadPoolFactory() {
    }

    /**
     * 有界队列舱壁池（不丢任务语义）。keepAlive 统一 60s。
     */
    public static ContextAwareThreadPoolExecutor bulkhead(String name, int corePoolSize,
                                                          int maximumPoolSize, int queueCapacity,
                                                          RejectedExecutionHandler handler) {
        return bulkhead(name, corePoolSize, maximumPoolSize, queueCapacity, handler, null);
    }

    /**
     * 有界队列舱壁池 + 指标埋点。
     */
    public static ContextAwareThreadPoolExecutor bulkhead(String name, int corePoolSize,
                                                          int maximumPoolSize, int queueCapacity,
                                                          RejectedExecutionHandler handler,
                                                          MeterRegistry registry) {
        ContextAwareThreadPoolExecutor pool = new ContextAwareThreadPoolExecutor(
                corePoolSize, maximumPoolSize, BULKHEAD_KEEP_ALIVE_SECONDS, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(queueCapacity),
                new NamedThreadFactory(name), handler);
        ThreadPoolMetrics.register(pool, name, registry);
        registerShutdownHook(pool, name);
        return pool;
    }

    /**
     * 单发不排队池（上一轮没跑完就跳过本轮语义）。
     */
    public static ContextAwareThreadPoolExecutor singleShot(String name,
                                                            RejectedExecutionHandler handler) {
        return singleShot(name, handler, null);
    }

    /**
     * 单发不排队池 + 指标埋点。
     */
    public static ContextAwareThreadPoolExecutor singleShot(String name,
                                                            RejectedExecutionHandler handler,
                                                            MeterRegistry registry) {
        ContextAwareThreadPoolExecutor pool = new ContextAwareThreadPoolExecutor(
                1, 1, 0L, TimeUnit.MILLISECONDS,
                new SynchronousQueue<>(),
                new NamedThreadFactory(name), handler);
        ThreadPoolMetrics.register(pool, name, registry);
        registerShutdownHook(pool, name);
        return pool;
    }

    /**
     * JVM 退出时兜底优雅停机。与 Spring Bean 的 @PreDestroy shutdown 幂等（重复 shutdown 无副作用），
     * 用于覆盖 static 单例池等没有 Spring 生命周期回调的场景。
     */
    private static void registerShutdownHook(ThreadPoolExecutor pool, String name) {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            pool.shutdown();
            try {
                if (!pool.awaitTermination(5, TimeUnit.SECONDS)) {
                    pool.shutdownNow();
                }
            } catch (InterruptedException e) {
                pool.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }, "thread-pool-shutdown-" + name));
    }
}
