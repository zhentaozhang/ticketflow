package com.ticketflow.service;

import com.ticketflow.base.BusinessThreadPool;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 基于全站业务线程池的提交后执行器。
 * <p>
 * 用 {@code BusinessThreadPool} 而不是裸线程：它有界、有指标、随容器优雅停机。
 * 池满时它抛 {@code RejectedExecutionException}（AbortPolicy，不静默丢任务），
 * 这里退回调用线程同步执行——宁可这次回调慢一点，也不能让
 * "订单已支付但节目数据没同步"悄悄消失（outbox 虽然会兜底，但那要多等一轮）。
 */
@Slf4j
@Component
public class AsyncPostCommitWorkDispatcher implements PostCommitWorkDispatcher {

    @Override
    public void dispatch(Runnable work) {
        try {
            BusinessThreadPool.execute(work);
        } catch (RuntimeException rejected) {
            log.warn("业务线程池拒绝，退化为同步执行提交后动作", rejected);
            work.run();
        }
    }
}
