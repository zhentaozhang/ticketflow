package com.ticketflow.program.schedule;

import com.ticketflow.core.DistributedLockConstants;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.redisson.servicelock.LockType;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.program.service.inventory.ProgramRecordTaskService;
import com.ticketflow.util.DateUtils;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 节目对账记录清理（program-service 侧）。
 * <p>
 * d_program_record_task 只用于触发对账：已处理（handle_status=2）且超过保留期的记录不再有业务价值。
 * 未处理记录永远不删——它们是"还没对齐"的证据。
 * <p>
 * 默认关闭；支持 dry-run 只统计不删除。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProgramRecordTaskCleanTask {

    private static final String[] LOCK_KEYS = {"all"};

    private final ProgramRecordTaskService programRecordTaskService;
    private final ServiceLockTool serviceLockTool;
    private final MeterRegistry meterRegistry;

    @Value("${ticketflow.retention.enabled:false}")
    private boolean enabled;

    @Value("${ticketflow.retention.dry-run:true}")
    private boolean dryRun;

    @Value("${ticketflow.retention.reconcile-days:7}")
    private int reconcileDays;

    @Value("${ticketflow.retention.batch-size:200}")
    private int batchSize;

    // 凌晨 03:50 低峰执行，避免与白天对账和下单争抢 DB
    @Scheduled(cron = "55 50 3 * * ?")
    public void run() {
        if (!enabled) {
            return;
        }
        RLock lock = serviceLockTool.getLock(LockType.Reentrant,
                DistributedLockConstants.PROGRAM_RECORD_TASK_CLEAN_LOCK, LOCK_KEYS);
        if (!serviceLockTool.tryLock(lock, "PROGRAM_RECORD_TASK_CLEAN")) {
            return;
        }
        try {
            if (dryRun) {
                // dry-run 必须真的统计：只打一行"仅统计不删除"等于什么都没观察到，
                // 也就无法据此决定要不要打开真实执行。
                long pendingRows = programRecordTaskService.countHandledBefore(
                        DateUtils.addDay(DateUtils.now(), -reconcileDays));
                log.info("节目对账记录清理 dry-run：符合条件 {} 行，本批上限 {}（reconcileDays={}）",
                        pendingRows, batchSize, reconcileDays);
                BusinessMetrics.increment(meterRegistry, Metrics.DATA_RETENTION_TOTAL,
                        Metrics.RESULT, Metrics.RESULT_DRY_RUN);
                return;
            }
            int deleted = programRecordTaskService.purgeHandledBefore(
                    DateUtils.addDay(DateUtils.now(), -reconcileDays), batchSize);
            log.info("节目对账记录清理完成，删除 {} 行", deleted);
            // 物理删除（原生 DELETE）而不是逻辑删除，所以这个桶是真的 success 而不是 logical_only
            BusinessMetrics.increment(meterRegistry, Metrics.DATA_RETENTION_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_SUCCESS);
        } catch (Exception e) {
            log.error("节目对账记录清理异常", e);
            BusinessMetrics.increment(meterRegistry, Metrics.DATA_RETENTION_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_ERROR);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }
}