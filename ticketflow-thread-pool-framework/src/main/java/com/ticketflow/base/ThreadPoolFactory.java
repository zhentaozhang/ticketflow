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

    /**
     * 等不到 MeterRegistry 的池：指标注册要等到 registry 真正可用（各业务服务的 actuator 提供），
     * 而静态池在类加载期就建好了。以前这条链路直接传 null，导致最忙的两个池
     * （business / program-record-task）在 Prometheus 里根本没有时间线。
     * 这里先攒着，等 {@link #attachDefaultRegistry} 时补注册。
     */
    private static final java.util.Map<String, ThreadPoolExecutor> PENDING_METRICS =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 已注册的 shutdown hook（池实例 → hook）。
     * <p>
     * 按<b>池实例</b>而不是池名索引：同名池会被重建（测试上下文刷新、devtools restart），
     * 按名字索引会让新池永远拿不到 hook（旧名字占着），而释放时又会误摘别人的 hook。
     */
    private static final java.util.Map<ThreadPoolExecutor, Thread> SHUTDOWN_HOOKS =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 已经可用的 registry。由 {@link #attachDefaultRegistry} 写入。
     * <p>
     * 有了它，binder 之后才创建的静态池也能立即挂上指标 —— 以前只靠 PENDING 补注册一次，
     * 之后创建的池永久停在 PENDING 里没有任何人再处理。
     */
    private static volatile MeterRegistry boundRegistry;

    private ThreadPoolFactory() {
    }

    /**
     * 把启动期建好的静态池补上指标。由各服务的自动配置在拿到 MeterRegistry 后调用一次。
     * <p>
     * 幂等：重复调用不会重复注册 gauge（Micrometer 按 name+tags 去重）。
     */
    /**
     * 释放某个池的 shutdown hook（池自己已经负责停机时调用，避免重复 awaitTermination 拖长停机）。
     */
    /**
     * 释放某个池自己的 shutdown hook。
     * <p>
     * 必须按池实例匹配：只按名字释放会误摘另一个同名池（重建后的新 pool）的 hook，
     * 那个池就再也没有兜底停机了。
     */
    public static void releaseShutdownHook(ThreadPoolExecutor pool) {
        if (pool == null) {
            return;
        }
        Thread hook = SHUTDOWN_HOOKS.remove(pool);
        removeHookQuietly(hook);
    }

    private static void removeHookQuietly(Thread hook) {
        if (hook == null) {
            return;
        }
        try {
            Runtime.getRuntime().removeShutdownHook(hook);
        } catch (IllegalStateException shuttingDown) {
            // JVM 已在关闭流程里：hook 正在/即将执行，remove 会抛这个异常，忽略即可
        }
    }

    public static void attachDefaultRegistry(MeterRegistry registry) {
        if (registry == null) {
            return;
        }
        boundRegistry = registry;
        // 逐个 remove 而不是 forEach + clear：clear 会把"遍历过程中新放进来"的池一起抹掉，
        // 那些池就永远没有指标了。
        PENDING_METRICS.forEach((name, pool) -> {
            if (PENDING_METRICS.remove(name) != null) {
                ThreadPoolMetrics.register(pool, name, registry);
            }
        });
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
        registerMetrics(name, pool, registry);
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
        registerMetrics(name, pool, registry);
        registerShutdownHook(pool, name);
        return pool;
    }

    /**
     * 注册指标：显式 registry 优先，其次用 already-bound 的默认 registry，
     * 都没有才进 PENDING 等 binder 补挂。
     */
    private static void registerMetrics(String name, ContextAwareThreadPoolExecutor pool, MeterRegistry registry) {
        MeterRegistry target = registry != null ? registry : boundRegistry;
        if (target != null) {
            ThreadPoolMetrics.register(pool, name, target);
            return;
        }
        PENDING_METRICS.put(name, pool);
    }

    /**
     * JVM 退出时兜底优雅停机。与 Spring Bean 的 @PreDestroy shutdown 幂等（重复 shutdown 无副作用），
     * 用于覆盖 static 单例池等没有 Spring 生命周期回调的场景。
     */
    private static void registerShutdownHook(ThreadPoolExecutor pool, String name) {
        // 按池实例去重：同一个池不重复注册（重复 add 会让退出时多次 awaitTermination）；
        // 但同名的新池必须各自拿到 hook —— 按名字去重会让重建后的池永远没有兜底停机。
        if (SHUTDOWN_HOOKS.containsKey(pool)) {
            return;
        }
        Thread hook = new Thread(() -> {
            pool.shutdown();
            try {
                if (!pool.awaitTermination(5, TimeUnit.SECONDS)) {
                    pool.shutdownNow();
                }
            } catch (InterruptedException e) {
                pool.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }, "thread-pool-shutdown-" + name);
        Thread existing = SHUTDOWN_HOOKS.putIfAbsent(pool, hook);
        if (existing != null) {
            return;
        }
        try {
            Runtime.getRuntime().addShutdownHook(hook);
        } catch (IllegalStateException shuttingDown) {
            // JVM 已在关闭流程里（正在 run hooks）：这时再 add 会抛异常，
            // 池的停机由 Spring 生命周期或进程退出本身覆盖。
            SHUTDOWN_HOOKS.remove(pool);
        }
    }
}