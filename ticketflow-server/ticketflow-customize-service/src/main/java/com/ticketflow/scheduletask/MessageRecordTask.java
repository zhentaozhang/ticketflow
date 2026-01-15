package com.ticketflow.scheduletask;

import com.ticketflow.observability.Metrics;
import com.ticketflow.redisson.servicelock.LockType;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.service.MessageRecordService;
import com.ticketflow.scheduling.ScheduledRoundRunner;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import static com.ticketflow.core.DistributedLockConstants.MESSAGE_RECORD_TASK_LOCK;

/**
 * 消息记录对账定时任务。定时扫描消息记录，确保生产者和消费者数据一致。
 * <p>
 * 对账会按「未对账」批次重投消息，多副本同时跑会把同一批消息重复重投；
 * 因此用分布式锁做单实例执行，拿不到锁的副本本轮直接跳过（下一分钟再来）。
 * <p>
 * 执行模型见 {@link ScheduledRoundRunner}：单线程不排队、跳过记 {@code result=skipped}、
 * 异常记 {@code result=error}。原先这里丢进 {@code BusinessThreadPool}（业务共用的舱壁池），
 * 尖峰期池满会直接抛拒绝异常，这一轮对账连日志都不一定留得下。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MessageRecordTask {

    private static final String[] LOCK_KEYS = {"all"};

    private final MessageRecordService messageRecordService;
    private final ServiceLockTool serviceLockTool;
        private final MeterRegistry meterRegistry;

    private final ScheduledRoundRunner runner =
            ScheduledRoundRunner.create("message-record-task", Metrics.MESSAGE_RECORD_TASK_TOTAL,
                    this::metricRegistry);

    @PreDestroy
    public void shutdown() {
        runner.shutdown();
    }

    @Scheduled(cron = "35 0/1 * * * ? ")
    public void reconciliationTask() {
        runner.submit(
                () -> serviceLockTool.getLock(LockType.Reentrant, MESSAGE_RECORD_TASK_LOCK, LOCK_KEYS),
                "其他实例正在执行消息记录对账，本轮跳过",
                messageRecordService::executeReconciliationTask);
    }

    /**
     * 只供 {@code this::metricRegistry} 用：字段初始化表达式里不能直接读 blank final 字段，
     * 方法引用把取值推迟到执行期，见 {@link ScheduledRoundRunner} 的延迟建池说明。
     */
    private MeterRegistry metricRegistry() {
        return meterRegistry;
    }
}