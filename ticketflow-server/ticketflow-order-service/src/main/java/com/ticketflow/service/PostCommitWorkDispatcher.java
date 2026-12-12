package com.ticketflow.service;

/**
 * 事务提交后「远程/重活」的执行器。
 * <p>
 * 抽成接口而不是直接在业务类里调 {@code BusinessThreadPool}，有两个原因：
 * <ol>
 *   <li><b>可测</b>：单测要验证「提交后确实推送了 outbox」，异步派发会让断言变成"等线程"，
 *       脆弱且慢。测试里注入同步实现（{@code Runnable::run}）就能直接断言；</li>
 *   <li><b>可换</b>：将来若改成 outbox-only 或换成专用池，只改实现，不动业务编排。</li>
 * </ol>
 */
public interface PostCommitWorkDispatcher {

    /**
     * 派发一段提交后工作。
     * <p>
     * 实现必须保证<b>不丢</b>：线程池拒绝时要退回调用线程执行，而不是静默丢弃。
     *
     * @param work 待执行的工作
     */
    void dispatch(Runnable work);
}
