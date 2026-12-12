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
 * <p>
 * <b>为什么有两个方法</b>：提交后工作分为两类，它们的失败后果完全不同——
 * <ul>
 *   <li>{@link #dispatchGuaranteed}：这次没跑就等于丢了。<b>池满时退回调用线程同步执行</b>。
 *       只放"已经写在 outbox 里、但想尽早推进一次"的工作（例如节目数据推送）——
 *       同步执行虽然拖慢本次回调，但至少把它推进了一步；</li>
 *   <li>{@link #dispatchBestEffort}：有一轮定时任务会兜底补做（出票由补票任务兜底）。
 *       <b>池满时直接丢弃并打指标</b>，绝不在回调线程上跑。
 *       以前所有工作都走"池满即同步"，结果是：积压时刻恰好是尖峰时刻，
 *       于是 Feign 调用和 DB 写在 Tomcat 回调线程上串行执行，
 *       把「异步化」的意义完全抵消掉。</li>
 * </ul>
 */
public interface PostCommitWorkDispatcher {

    /**
     * 派发一段「必须尝试」的提交后工作：池满时退回调用线程同步执行，不丢。
     *
     * @param work 待执行的工作
     */
    void dispatchGuaranteed(Runnable work);

    /**
     * 派发一段「有兜底」的提交后工作：池满时直接丢弃（并打指标），绝不在调用线程上跑。
     *
     * @param work 待执行的工作
     */
    void dispatchBestEffort(Runnable work);
}
