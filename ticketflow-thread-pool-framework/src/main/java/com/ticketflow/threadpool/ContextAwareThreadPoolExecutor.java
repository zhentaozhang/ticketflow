package com.ticketflow.threadpool;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 上下文感知（Context-Aware）线程池执行器。
 * <p>
 * 解决生产环境下多线程池异步执行时 MDC（trace_id、span_id）与业务上下文（gray、userId）丢失的断流隐患。
 * 继承自标准 {@link ThreadPoolExecutor}，在任务提交（execute/submit）的瞬间捕获父线程的
 * Log4j2/SLF4J MDC 上下文与 {@link com.ticketflow.threadlocal.BaseParameterHolder} 业务上下文快照；
 * 并在子线程实际调度执行时预置上下文，执行完毕后安全还原现场，防止线程复用产生串号与内存泄漏。
 */
public class ContextAwareThreadPoolExecutor extends ThreadPoolExecutor {

    public ContextAwareThreadPoolExecutor(int corePoolSize,
                                         int maximumPoolSize,
                                         long keepAliveTime,
                                         TimeUnit unit,
                                         BlockingQueue<Runnable> workQueue) {
        super(corePoolSize, maximumPoolSize, keepAliveTime, unit, workQueue);
    }

    public ContextAwareThreadPoolExecutor(int corePoolSize,
                                         int maximumPoolSize,
                                         long keepAliveTime,
                                         TimeUnit unit,
                                         BlockingQueue<Runnable> workQueue,
                                         ThreadFactory threadFactory) {
        super(corePoolSize, maximumPoolSize, keepAliveTime, unit, workQueue, threadFactory);
    }

    public ContextAwareThreadPoolExecutor(int corePoolSize,
                                         int maximumPoolSize,
                                         long keepAliveTime,
                                         TimeUnit unit,
                                         BlockingQueue<Runnable> workQueue,
                                         RejectedExecutionHandler handler) {
        super(corePoolSize, maximumPoolSize, keepAliveTime, unit, workQueue, handler);
    }

    public ContextAwareThreadPoolExecutor(int corePoolSize,
                                         int maximumPoolSize,
                                         long keepAliveTime,
                                         TimeUnit unit,
                                         BlockingQueue<Runnable> workQueue,
                                         ThreadFactory threadFactory,
                                         RejectedExecutionHandler handler) {
        super(corePoolSize, maximumPoolSize, keepAliveTime, unit, workQueue, threadFactory, handler);
    }

    @Override
    public void execute(Runnable command) {
        if (command == null) {
            super.execute(null);
            return;
        }
        super.execute(BaseThreadPool.wrapTask(command,
                BaseThreadPool.getContextForTask(),
                BaseThreadPool.getContextForHold()));
    }

}
