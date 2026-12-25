package com.ticketflow.scheduling;

import com.ticketflow.threadpool.ThreadPoolFactory;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import java.util.function.Supplier;

/**
 * 定时任务「单轮执行」骨架：把 order / pay / customize 三个服务里逐字抄了 8 遍的那段
 * <i>提交执行器 → 抢分布式锁（不等待）→ 抢不到就跳过并记 skipped → 跑业务 → 兜异常 → finally 解锁</i>
 * 收口到一处。
 * <p>
 * <b>为什么值得收口</b>：8 处抄写里每一处都漏了一点东西——有的没记 skipped 指标、有的没记 error 指标、
 * 有的 finally 里解锁不兜异常（解锁抛异常会让 finally 吞掉本轮真正的失败）、有的甚至把任务丢进
 * 尖峰期最忙的业务线程池（{@code BusinessThreadPool}，满了就抛 {@code RejectedExecutionException}，
 * 那一轮直接消失且只有一条日志）。这些差异不是「各任务风格不同」，而是「当初抄的时候手滑没手滑」。
 * 收口之后，「跳过必须留指标」「异常必须被吞掉」「解锁必须兜异常」变成结构性保证，
 * 而不是每加一个定时任务都要重新记得一次。
 * <p>
 * <b>为什么放这里而不是 redisson 模块</b>：本类只依赖 {@link Lock}（JDK 接口，Redisson 的 {@code RLock}
 * 实现了它）与线程池/指标两件事，不 import 任何 redisson 类型。锁对象由调用方通过 {@link Supplier}
 * 传入，因此框架模块之间不必为了这个骨架新增依赖边。
 * <p>
 * <b>执行模型</b>：单线程 + 不排队（{@link ThreadPoolFactory#singleShot}）。语义是
 * 「上一轮还没跑完，这一轮就跳过」——这些任务扫的都是同一个时间窗，跳过一轮不会漏数据，
 * 但两轮并发只会让数据库把同样的活做两遍。
 * <p>
 * <b>生命周期</b>：池在第一次 {@link #submit} 时创建，不是构造时。原因有两个：
 * 一是 {@code MeterRegistry} 是注入字段，构造期还可能是 null，那时建池会让池容量指标静默不注册；
 * 二是这样调用方不必写 {@code @PostConstruct} 样板，字段直接 {@code = ScheduledRoundRunner.create(...)} 即可。
 * {@link ThreadPoolFactory} 已注册 JVM shutdown hook，{@link #shutdown()} 只为 Spring 容器关闭时提前收口。
 */
@Slf4j
public final class ScheduledRoundRunner {

    /**
     * 抢不到锁时不等待：抢不到说明另一个实例正在跑同一轮，等它没有意义（下一轮自然会再来）。
     */
    private static final long NO_WAIT_SECONDS = 0L;

    private final String taskName;

    private final String metricName;

    /**
     * 指标注册表用 Supplier 而不是直接持有：调用方的 {@code MeterRegistry} 是 {@code @Autowired} 注入字段，
     * 在字段初始化表达式里（{@code = ScheduledRoundRunner.create(...)}）读到的还是 null。
     * 每次埋点现取，才能拿到注入后的真实实例；为 null 时 {@link BusinessMetrics} 静默降级。
     */
    private final Supplier<MeterRegistry> meterRegistrySupplier;

    /**
     * 懒创建，见类注释「生命周期」。volatile + 双重检查：{@code submit} 会被调度线程反复调用。
     */
    private volatile ThreadPoolExecutor executor;

    private ScheduledRoundRunner(String taskName, String metricName,
                                 Supplier<MeterRegistry> meterRegistrySupplier) {
        this.taskName = taskName;
        this.metricName = metricName;
        this.meterRegistrySupplier = meterRegistrySupplier;
    }

    /**
     * 创建一个任务专用的单轮执行器。
     *
     * @param taskName      任务名，同时作为线程名前缀（{@code <taskName>-thread-1}）与日志标识
     * @param metricName    轮次结果指标名（见 {@link Metrics}），tags 固定为 {@code result=<分桶>}
     * @param meterRegistrySupplier 指标注册表取值器，允许返回 null（单元测试 / 无 actuator 上下文，埋点静默降级）
     */
    public static ScheduledRoundRunner create(String taskName, String metricName,
                                              Supplier<MeterRegistry> meterRegistrySupplier) {
        return new ScheduledRoundRunner(taskName, metricName, meterRegistrySupplier);
    }

    private MeterRegistry registry() {
        return meterRegistrySupplier == null ? null : meterRegistrySupplier.get();
    }

    /**
     * 提交一轮执行。不阻塞调用线程：真正的抢锁与业务在任务线程里跑。
     *
     * @param lockSupplier   返回本轮互斥锁（每次调用都应重新取，锁名带业务 key）
     * @param skipLogMessage 抢不到锁时的日志文案（各任务自带业务语义，故由调用方给）
     * @param round          本轮业务体；抛出的异常由本类兜住，不会打断后续调度
     */
    public void submit(Supplier<Lock> lockSupplier, String skipLogMessage, Runnable round) {
        executor().execute(() -> runRound(lockSupplier, skipLogMessage, round));
    }

    private ThreadPoolExecutor executor() {
        ThreadPoolExecutor current = executor;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (executor == null) {
                executor = ThreadPoolFactory.singleShot(taskName,
                        (runnable, pool) -> {
                            // 上一轮还没跑完：这是「跳过」而不是「失败」，指标分桶与锁冲突一致
                            log.warn("{} 上一轮仍在执行，本轮跳过", taskName);
                            BusinessMetrics.increment(registry(), metricName,
                                    Metrics.RESULT, Metrics.RESULT_SKIPPED);
                            // 轮次口径也要记 skipped：否则"每轮都在被跳过"这种最典型的停摆形态
                            // 在 ticketflow_scheduled_round_total 上完全不可见（三态缺一）。
                            recordRound(Metrics.RESULT_SKIPPED);
                        },
                        registry());
            }
            return executor;
        }
    }

    /**
     * 轮次结果埋点：{@code ticketflow_scheduled_round_total{task=..., result=success|skipped|error}}。
     * <p>
     * 这是"任务是否还在运行"的唯一统一口径。success 必须与 skipped/error 一样逐轮记录，
     * 否则看板只能写 {@code absent_over_time(...)}，分不清"没跑"和"跑了但没产出"。
     */
    private void recordRound(String result) {
        BusinessMetrics.increment(registry(), Metrics.SCHEDULED_ROUND_TOTAL,
                "task", taskName, Metrics.RESULT, result);
    }

    private void runRound(Supplier<Lock> lockSupplier, String skipLogMessage, Runnable round) {
        Lock lock = null;
        boolean locked = false;
        try {
            // getLock 也可能抛（Redis 不可用）：放在 try 里，否则异常逃出任务线程就只剩一条栈，
            // 指标上看不到 error，告警也不会响
            lock = lockSupplier.get();
            locked = lock.tryLock(NO_WAIT_SECONDS, TimeUnit.SECONDS);
            if (!locked) {
                log.info(skipLogMessage);
                BusinessMetrics.increment(registry(), metricName,
                        Metrics.RESULT, Metrics.RESULT_SKIPPED);
                recordRound(Metrics.RESULT_SKIPPED);
                return;
            }
            round.run();
            // 轮次结果统一记到 SCHEDULED_ROUND_TOTAL（tag: task + result）：
            // 任务体自己的 metric 往往是"逐单/逐条"语义（退款单、账单、节目），
            // 往里塞一条"轮次 success"会污染它的成功率和分母。
            // 单独一个 round 指标才能回答"这个任务到底还在不在跑"。
            recordRound(Metrics.RESULT_SUCCESS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("{} 获取分布式锁被中断", taskName, e);
        } catch (Exception e) {
            // 任务异常必须吞掉：抛出去会让调度线程取消后续触发，一次抖动就变成永久停摆
            log.error("{} 执行异常", taskName, e);
            BusinessMetrics.increment(registry(), metricName,
                    Metrics.RESULT, Metrics.RESULT_ERROR);
            recordRound(Metrics.RESULT_ERROR);
        } finally {
            if (locked) {
                try {
                    lock.unlock();
                } catch (Exception e) {
                    // 释放失败不影响本轮结果：锁到期会自动释放
                    log.warn("{} 释放分布式锁失败", taskName, e);
                }
            }
        }
    }

    /**
     * 停止接收新的一轮。与 {@link ThreadPoolFactory} 注册的 JVM shutdown hook 幂等。
     */
    public void shutdown() {
        ThreadPoolExecutor current = executor;
        if (current != null) {
            ThreadPoolFactory.releaseShutdownHook(current);
            current.shutdown();
        }
    }
}