package com.ticketflow.threadpool;



import java.util.concurrent.Callable;
import java.util.concurrent.Future;

/**
 * 全局业务线程池。
 * 用于定时任务、异步补偿、数据初始化等并行操作，
 * 避免占用 Tomcat / Gateway 的工作线程。
 * <p>
 * 已统一走 {@link ThreadPoolFactory#bulkhead} 治理层：上下文传播（MDC traceId / BaseParameterHolder）
 * 由 {@link ContextAwareThreadPoolExecutor} 在 execute/submit 时自动透传，无需手动
 * {@code BaseThreadPool.wrapTask}；线程命名、指标埋点与优雅停机由工厂统一收口。
 * 拒绝策略保留 {@code BusinessAbortPolicy}（记录队列积压/活跃线程/池大小后抛异常），
 * 与「不丢任务」的 CallerRunsPolicy 语义互斥，故未改用 bulkhead 默认拒绝策略。
 */
public class BusinessThreadPool {
    private static final ContextAwareThreadPoolExecutor EXECUTOR = ThreadPoolFactory.bulkhead(
            /* 池名（线程名 business-thread-N，指标 tag pool=business） */
            "business",
            /* corePoolSize = CPU + 1（IO 密集型场景预留） */
            intEnv("TICKETFLOW_BUSINESS_POOL_CORE", Runtime.getRuntime().availableProcessors() + 1),
            /* maxPoolSize = CPU × 5 */
            intEnv("TICKETFLOW_BUSINESS_POOL_MAX", Runtime.getRuntime().availableProcessors() * 5),
            /* workQueue = 600，有界防 OOM */
            intEnv("TICKETFLOW_BUSINESS_POOL_QUEUE", 600),
            /* 拒绝策略：记录积压/活跃/池大小后抛异常（原有语义，不丢任务但显式失败） */
            new ThreadPoolRejectHandler.BusinessAbortPolicy());
    /**
     * 线程池容量支持环境变量覆盖，默认仍按 CPU 推导。
     * <p>
     * 为什么需要：容器被限到 4 核时默认 maxPoolSize = 20、队列 600，而每笔下单要投 2~3 个
     * 异步任务（限购计数预热、延迟取消投递）。250 rps 下实测队列 598/600、10 分钟拒绝 4504 次，
     * 「跳过限购预热」会让用户后续下单被限购拒绝，「跳过取消消息」会让订单永不释放。
     * 压测/大促环境按 TICKETFLOW_BUSINESS_POOL_MAX / _QUEUE 上调，默认值不变。
     */
    private static int intEnv(String name, int defaultValue) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(value.trim());
            return parsed > 0 ? parsed : defaultValue;
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private BusinessThreadPool() {
    }

    /**
     * 提交无返回值任务（自动透传 MDC 与 BaseParameterHolder 上下文）。
     *
     * @param r 待执行任务
     */
    public static void execute(Runnable r) {
        EXECUTOR.execute(r);
    }

    /**
     * 提交带返回值任务（自动透传 MDC 与 BaseParameterHolder 上下文）。
     *
     * @param c 待执行任务
     * @param <T> 返回值类型
     * @return 异步执行结果
     */
    public static <T> Future<T> submit(Callable<T> c) {
        return EXECUTOR.submit(c);
    }
}
