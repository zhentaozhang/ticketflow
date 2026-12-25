package com.ticketflow.order.service.order;

import com.ticketflow.base.BusinessThreadPool;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.function.Consumer;

/**
 * 基于全站业务线程池的提交后执行器。
 * <p>
 * 用 {@code BusinessThreadPool} 而不是裸线程：它有界、有指标、随容器优雅停机。
 * 池满时它抛 {@code RejectedExecutionException}（AbortPolicy），两种派发语义分别处理
 * （见 {@link PostCommitWorkDispatcher}）：
 * <ul>
 *   <li>{@code dispatchGuaranteed}：退回调用线程同步执行——宁可这次回调慢一点，
 *       也不能让"订单已支付但节目数据没同步"悄悄消失（outbox 虽然会兜底，但那要多等一轮）；</li>
 *   <li>{@code dispatchBestEffort}：丢弃 + 打 {@link Metrics#POST_COMMIT_DISPATCH_TOTAL} 的
 *       rejected 桶。这类工作有定时任务兜底，在回调线程上跑只会拖长响应时间。</li>
 * </ul>
 * <p>
 * {@code submitter} 是一层间接：生产注入 {@code BusinessThreadPool::execute}，
 * 测试注入"必然抛拒绝"的实现来验证两条分支。否则要打满静态池才能测，
 * 既污染同 JVM 的其它测试，也测不准（池是 static 的）。
 */
@Slf4j
@Component
public class AsyncPostCommitWorkDispatcher implements PostCommitWorkDispatcher {

    private final MeterRegistry meterRegistry;
    private final Consumer<Runnable> submitter;

    @Autowired
    public AsyncPostCommitWorkDispatcher(MeterRegistry meterRegistry) {
        this(meterRegistry, BusinessThreadPool::execute);
    }

    AsyncPostCommitWorkDispatcher(MeterRegistry meterRegistry, Consumer<Runnable> submitter) {
        this.meterRegistry = meterRegistry;
        this.submitter = submitter;
    }

    @Override
    public void dispatchGuaranteed(Runnable work) {
        try {
            submitter.accept(work);
            BusinessMetrics.increment(meterRegistry, Metrics.POST_COMMIT_DISPATCH_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_DISPATCHED);
        } catch (RuntimeException rejected) {
            logRejected("退化为同步执行", rejected);
            BusinessMetrics.increment(meterRegistry, Metrics.POST_COMMIT_DISPATCH_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_SYNC_FALLBACK);
            work.run();
        }
    }

    @Override
    public void dispatchBestEffort(Runnable work) {
        try {
            submitter.accept(work);
            BusinessMetrics.increment(meterRegistry, Metrics.POST_COMMIT_DISPATCH_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_DISPATCHED);
        } catch (RuntimeException rejected) {
            // 这里刻意不 run()：这类工作有定时任务兜底，在回调线程上跑只会把响应时间拉长。
            // 但丢弃必须留下计数，否则"异步化把活悄悄丢了"完全静默。
            logRejected("丢弃（有定时任务兜底）", rejected);
            BusinessMetrics.increment(meterRegistry, Metrics.POST_COMMIT_DISPATCH_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_REJECTED);
        }
    }

    private void logRejected(String action, RuntimeException rejected) {
        log.warn("业务线程池拒绝，提交后动作{}", action, rejected);
    }
}
