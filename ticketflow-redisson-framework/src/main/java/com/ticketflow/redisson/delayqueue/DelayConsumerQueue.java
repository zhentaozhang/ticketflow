package com.ticketflow.redisson.delayqueue;

import com.ticketflow.trace.TraceContextHandle;
import com.ticketflow.trace.TraceContextUtil;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RAtomicLong;
import org.redisson.api.RDelayedQueue;
import org.redisson.api.RList;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 延迟队列消费端。
 *
 * 双线程池架构：
 *   listenStartThreadPool（1 线程）→ 阻塞 RBlockingQueue.take()，取出到期消息
 *                                     ↓ 提交到
 *   executeTaskThreadPool（可配置）→ 并行执行 ConsumerTask.execute()
 *
 * RBlockingQueue 的 take() 不能并发（单线程监听），因此消费端把消息取出后
 * 交给工作线程池处理，避免阻塞新到期的消息。
 *
 * 可靠性：RBlockingQueue.take() 出队即代表消息「物理删除」，业务执行抛异常时
 * 消息不会自动回到队列。因此消费失败时按递增退避重投回延迟队列（最多 maxRetry 次），
 * 超过重试上限后转入死信队列（topic + ":dead-letter"）并告警，避免订单超时取消等任务被静默丢弃。
 *
 * listenStart() 使用 AtomicBoolean + synchronized 确保只启动一次。
 *
 * @see ConsumerTask 消费任务接口
 * @see DelayBaseQueue 底层的 RBlockingQueue
 */
@Slf4j
public class DelayConsumerQueue extends DelayBaseQueue{

    /**
     * 死信保留天数。死信队列必须设 TTL，否则只能靠人工 redis-cli 清理；
     * 7 天足够排查与重放，同时不会让死信无限堆积。
     */
    private static final int DEAD_LETTER_RETAIN_DAYS = 7;

    /** 停机时等待执行池排空的时间上限（秒）。 */
    private static final long SHUTDOWN_WAIT_SECONDS = 10L;

    private final AtomicInteger listenStartThreadCount = new AtomicInteger(1);
    
    private final AtomicInteger executeTaskThreadCount = new AtomicInteger(1);
    
    private final ThreadPoolExecutor listenStartThreadPool;
    
    private final ThreadPoolExecutor executeTaskThreadPool;
    
    private final AtomicBoolean runFlag = new AtomicBoolean(false);

    /**
     * 监听循环运行标志。shutdown() 置 false 并 shutdownNow 打断 take()，让监听线程退出。
     * 不能用 {@code while(!Thread.interrupted())}：捕获 InterruptedException 后若不 break
     * 也不恢复中断标记，循环会再次阻塞在 take()，线程永远退不出。
     */
    private volatile boolean running = true;

    private final ConsumerTask consumerTask;

    /** 主题名（含分区后缀），用于构造重试计数与死信队列的 key。 */
    private final String relTopic;

    /** 消息重投用的延迟队列（与生产端共享同一 Redisson 延迟队列）。 */
    private final RDelayedQueue<String> retryDelayedQueue;

    /** 死信队列：超过重试上限的消息转入此处，供人工/告警处理。 */
    private final RList<String> deadLetterQueue;

    /** 死信队列 key（topic + ":dead-letter"），用于指标标签与人工寻址。 */
    private final String deadLetterTopic;

    /**
     * 延迟队列基础配置。死信观测回调在调用时才从它取：监听器由业务服务的
     * DeadLetterListenerBinder 在容器启动阶段绑定，早于 ApplicationStartedEvent 创建队列，
     * 但取时再读可以避免「绑定晚于队列创建」导致监听器永远为空。
     */
    private final DelayQueueBasePart delayQueueBasePart;

    /** 消费失败最大重试次数。 */
    private final int maxRetry;

    /** 重试基础退避时间（秒）。 */
    private final long retryBackoffSeconds;

    public DelayConsumerQueue(DelayQueueBasePart delayQueueBasePart, ConsumerTask consumerTask, String relTopic){
        super(delayQueueBasePart.getRedissonClient(),relTopic);
        this.relTopic = relTopic;
        this.retryDelayedQueue = delayQueueBasePart.getRedissonClient().getDelayedQueue(blockingQueue);
        this.deadLetterTopic = relTopic + ":dead-letter";
        this.deadLetterQueue = delayQueueBasePart.getRedissonClient().getList(deadLetterTopic);
        this.delayQueueBasePart = delayQueueBasePart;
        this.consumerTask = consumerTask;
        this.maxRetry = delayQueueBasePart.getDelayQueueProperties().getMaxRetry();
        this.retryBackoffSeconds = delayQueueBasePart.getDelayQueueProperties().getRetryBackoffSeconds();
        this.listenStartThreadPool = new ThreadPoolExecutor(1,1,60, 
                TimeUnit.SECONDS,new LinkedBlockingQueue<>(),r -> {
                    Thread t = new Thread(Thread.currentThread().getThreadGroup(), r,
                            "listen-start-thread-" + listenStartThreadCount.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                });
        this.executeTaskThreadPool = new ThreadPoolExecutor(
                delayQueueBasePart.getDelayQueueProperties().getCorePoolSize(),
                delayQueueBasePart.getDelayQueueProperties().getMaximumPoolSize(),
                delayQueueBasePart.getDelayQueueProperties().getKeepAliveTime(),
                delayQueueBasePart.getDelayQueueProperties().getUnit(),
                new LinkedBlockingQueue<>(delayQueueBasePart.getDelayQueueProperties().getWorkQueueSize()),
                r -> {
                    Thread t = new Thread(Thread.currentThread().getThreadGroup(), r,
                            "delay-queue-consume-thread-" + executeTaskThreadCount.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                },
                // 有界队列 + 默认 AbortPolicy 会在饱和时抛 RejectedExecutionException，
                // 而消息此时已从 Redis 取出（take 已消费），异常被外层 catch(Throwable) 吞掉 → 消息永久丢失。
                // CallerRunsPolicy 让监听线程亲自执行，形成背压、绝不丢消息。
                new ThreadPoolExecutor.CallerRunsPolicy());
    }
    
    /**
     * 启动监听循环（幂等）：单线程 take 到期消息并提交到执行池，
     * 消费失败按递增退避重投延迟队列，超过 maxRetry 转入死信队列。
     */
    public synchronized void listenStart(){
        // runFlag 保证每个 topic 只启动一个 take 循环；重复调用直接返回，避免同一队列被两个线程抢消息。
        if (!runFlag.get()) {
            runFlag.set(true);
            listenStartThreadPool.execute(() -> {
                while (running) {
                    try {
                        assert blockingQueue != null;
                        String content = blockingQueue.take();
                        executeTaskThreadPool.execute(new QueuedMessage(content, () -> {
                            TraceContextUtil.UnwrapResult unwrapResult = TraceContextUtil.unwrap(content);
                            try (TraceContextHandle handle = TraceContextUtil.openScope(unwrapResult.getHeaders())) {
                                try {
                                    consumerTask.execute(unwrapResult.getPayload());
                                    clearRetryCount(content);
                                } catch (Exception e) {
                                    handleConsumeFailure(content, e);
                                }
                            }
                        }));

                    } catch (InterruptedException e) {
                        // 关停信号：恢复中断标记并退出循环（漏掉 break 会让线程一直阻塞在 take）
                        Thread.currentThread().interrupt();
                        break;
                    } catch (Throwable e) {
                        log.error("blockingQueue take error",e);
                    }
                }
            });
        }
    }

    /**
     * 消费失败处理：按递增退避重投回延迟队列，超过上限后转入死信队列。
     * 业务消费者需保证幂等（重投可能造成重复执行）。
     */
    private void handleConsumeFailure(String content, Exception e) {
        int attempt = (int) incrementRetryCount(content);
        if (attempt <= maxRetry) {
            long delay = attempt * retryBackoffSeconds;
            try {
                retryDelayedQueue.offer(content, delay, TimeUnit.SECONDS);
                log.warn("延迟队列消费失败，将于 {}s 后第 {} 次重试 topic : {}", delay, attempt, relTopic, e);
            } catch (Exception rethrowException) {
                log.error("延迟队列消费失败消息重投失败，转入死信 topic : {}", relTopic, rethrowException);
                moveToDeadLetter(content, e);
            }
        } else {
            log.error("延迟队列消费失败已达重试上限 {}，转入死信 topic : {}", maxRetry, relTopic, e);
            moveToDeadLetter(content, e);
        }
    }

    private void moveToDeadLetter(String content, Exception e) {
        int deadLetterSize = 0;
        try {
            deadLetterQueue.add(content);
            // 死信必须设 TTL 且可读：永不过期又没有读取方，进了死信就等于黑洞。
            deadLetterQueue.expire(DEAD_LETTER_RETAIN_DAYS, TimeUnit.DAYS);
            deadLetterSize = deadLetterQueue.size();
            log.error("[DEAD_LETTER_EVENT] 消息已转入死信队列 topic : {} deadLetterQueueSize : {} content : {}",
                    deadLetterTopic, deadLetterSize, content, e);
        } catch (Exception deadLetterException) {
            log.error("[DEAD_LETTER_ALERT] 写入死信队列失败，消息丢失需紧急人工处理 topic : {} content : {}",
                    relTopic, content, deadLetterException);
        } finally {
            clearRetryCount(content);
            notifyDeadLetter(content, deadLetterSize, e);
        }
    }

    /**
     * 通知业务侧监听器（打点/告警）。
     *
     * 监听器自身抛异常不能影响死信落库结果，也不能再抛回消费线程（否则会被框架当成
     * 又一次消费失败，造成重试计数与死信状态错乱），因此这里只记 warn。
     */
    private void notifyDeadLetter(String content, int deadLetterSize, Throwable cause) {
        try {
            delayQueueBasePart.getDeadLetterListener().onDeadLetter(relTopic, deadLetterTopic, content, deadLetterSize, cause);
        } catch (Exception listenerException) {
            log.warn("延迟队列死信监听器执行异常 topic : {}", relTopic, listenerException);
        }
    }

    private RAtomicLong retryCounter(String content) {
        return redissonClient.getAtomicLong(relTopic + ":retry:" + sha256Prefix(content));
    }

    private static String sha256Prefix(String content) {
        if (content == null) {
            return "0";
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(content.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 16);
        } catch (NoSuchAlgorithmException e) {
            return String.valueOf(Math.abs((long) Objects.hashCode(content)));
        }
    }

    private long incrementRetryCount(String content) {
        RAtomicLong counter = retryCounter(content);
        long count = counter.incrementAndGet();
        // 计数保留 1 小时，避免长期堆积；正常消费成功会立即删除
        counter.expire(1, TimeUnit.HOURS);
        return count;
    }

    private void clearRetryCount(String content) {
        try {
            retryCounter(content).delete();
        } catch (Exception e) {
            log.warn("清理延迟队列重试计数失败 topic : {}", relTopic, e);
        }
    }

    /**
     * 队列主题（含分区后缀），用于运维定位死信 key。
     *
     * @return 主题名
     */
    public String getRelTopic() {
        return relTopic;
    }

    /**
     * 读取死信队列中的消息（供运维巡检与人工重放使用）。
     * <p>
     * 死信不能只写不读：运维看不到内容也无法重放，只能登录 Redis 手工处理。
     *
     * @param limit 最多读取条数，&lt;=0 时返回空列表
     * @return 死信消息列表
     */
    public List<String> getDeadLetterMessages(int limit) {
        if (limit <= 0) {
            return Collections.emptyList();
        }
        return deadLetterQueue.range(0, limit - 1);
    }
    
    /**
     * 关闭指定执行池（异常只记日志，不抛出）。
     *
     * @param executorService 待关闭的执行池，可为 null
     */
    public void destroy(ExecutorService executorService) {
        try {
            if (Objects.nonNull(executorService)) {
                executorService.shutdown();
            }
        } catch (Exception e) {
            log.error("destroy error",e);
        }
    }

    /**
     * 优雅停机：先停监听，再把「已出队但还没执行」的消息重新投回延迟队列。
     * <p>
     * take() 出队即物理删除：如果此时执行池已 shutdown（或恰好被中断），
     * execute() 抛的 RejectedExecutionException 会被监听循环的 catch(Throwable) 吞掉 ——
     * 消息既没重试也没进死信，只留一行日志。这条路径在每次发布时都会命中。
     */
    public void shutdown() {
        running = false;
        // shutdownNow 会中断阻塞在 take() 的监听线程，配合 running=false 使其退出
        destroy(listenStartThreadPool);
        try {
            listenStartThreadPool.shutdownNow();
        } catch (Exception e) {
            log.error("destroy listenStartThreadPool error", e);
        }
        int drained = 0;
        try {
            executeTaskThreadPool.shutdown();
            if (!executeTaskThreadPool.awaitTermination(SHUTDOWN_WAIT_SECONDS, TimeUnit.SECONDS)) {
                // shutdownNow 会把队列里没执行的任务「取出来返回」，同时把它们从队列移除。
                // 必须先接住这个返回值再回投 —— 否则 drain 从队列里 poll 到的永远是空集合，
                // 那条路径上的消息照样丢，只是多打了一行「回投了 0 条」。
                List<Runnable> notStarted = executeTaskThreadPool.shutdownNow();
                drained += requeueAll(notStarted);
            }
        } catch (InterruptedException e) {
            drained += requeueAll(executeTaskThreadPool.shutdownNow());
            Thread.currentThread().interrupt();
        }
        // 正常 shutdown 后队列可能仍有残留（线程空闲但队列非空时队列不会被清）
        drained += drainQueuedToRetry();
        if (drained > 0) {
            log.warn("停机前把 {} 条已出队未执行的消息投回延迟队列 topic : {}", drained, relTopic);
        }
    }

    /**
     * 把执行池队列里残留的消息投回延迟队列（0 延迟，立即重新可取）。
     * <p>
     * 幂等由业务消费者保证（重投可能造成重复执行，见类注释的可靠性说明）。
     */
    private int drainQueuedToRetry() {
        int drained = 0;
        try {
            Runnable task;
            while ((task = executeTaskThreadPool.getQueue().poll()) != null) {
                if (requeue(task)) {
                    drained++;
                }
            }
        } catch (Exception e) {
            log.error("停机回投残留消息失败，需人工核对该 topic 的积压 topic : {} drained : {}", relTopic, drained, e);
        }
        return drained;
    }

    /**
     * 把 {@code shutdownNow} 取出来的未执行任务回投。
     */
    private int requeueAll(List<Runnable> tasks) {
        if (tasks == null || tasks.isEmpty()) {
            return 0;
        }
        int drained = 0;
        for (Runnable task : tasks) {
            try {
                if (requeue(task)) {
                    drained++;
                }
            } catch (Exception e) {
                log.error("停机回投单条消息失败 topic : {}", relTopic, e);
            }
        }
        return drained;
    }

    private boolean requeue(Runnable task) {
        if (!(task instanceof QueuedMessage queuedMessage)) {
            return false;
        }
        retryDelayedQueue.offer(queuedMessage.content(), 0, TimeUnit.SECONDS);
        return true;
    }

    /**
     * 执行池里的任务包装：既执行真正的消费逻辑，又保留原始消息内容，
     * 停机时才可能把它回投回延迟队列（普通 lambda 拿不到 content）。
     */
    private record QueuedMessage(String content, Runnable delegate) implements Runnable {

        @Override
        public void run() {
            delegate.run();
        }
    }
}