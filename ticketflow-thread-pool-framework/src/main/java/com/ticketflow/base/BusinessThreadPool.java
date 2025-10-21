package com.ticketflow.base;


import com.ticketflow.rejectedexecutionhandler.ThreadPoolRejectedExecutionHandler;

import java.util.concurrent.Callable;
import java.util.concurrent.Future;

/**
 * 全局业务线程池。
 * 用于定时任务、异步补偿、数据初始化等并行操作，
 * 避免占用 Tomcat / Gateway 的工作线程。
 * <p>
 * 已统一走 {@link ThreadPoolFactory#bulkhead} 治理层：上下文传播（MDC traceId / BaseParameterHolder）
 * 由 {@link ContextAwareThreadPoolExecutor} 在 execute/submit 时自动透传，
 * 不再手动 {@code BaseThreadPool.wrapTask}；线程命名、指标埋点与优雅停机由工厂统一收口。
 * 拒绝策略保留 {@code BusinessAbortPolicy}（记录队列积压/活跃线程/池大小后抛异常），
 * 与「不丢任务」的 CallerRunsPolicy 语义互斥，故未改用 bulkhead 默认拒绝策略。
 */
public class BusinessThreadPool {
    private static final ContextAwareThreadPoolExecutor EXECUTOR = ThreadPoolFactory.bulkhead(
            /* 池名（线程名 business-thread-N，指标 tag pool=business） */
            "business",
            /* corePoolSize = CPU + 1（IO 密集型场景预留） */
            Runtime.getRuntime().availableProcessors() + 1,
            /* maxPoolSize = CPU × 5 */
            Runtime.getRuntime().availableProcessors() * 5,
            /* workQueue = 600，有界防 OOM */
            600,
            /* 拒绝策略：记录积压/活跃/池大小后抛异常（原有语义，不丢任务但显式失败） */
            new ThreadPoolRejectedExecutionHandler.BusinessAbortPolicy());

    private BusinessThreadPool() {
    }

    public static void execute(Runnable r) {
        EXECUTOR.execute(r);
    }

    public static <T> Future<T> submit(Callable<T> c) {
        return EXECUTOR.submit(c);
    }
}
