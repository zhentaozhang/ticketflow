package com.ticketflow.program.schedule;

import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.redisson.lock.LockType;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.scheduling.ScheduledRoundRunner;
import com.ticketflow.program.search.SearchIndexService;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

import static com.ticketflow.constant.DistributedLockConstants.ES_INDEX_RETRY_TASK_LOCK;

/**
 * 节目 ES 索引失败补偿任务。
 * <p>
 * {@link SearchIndexService} 在写入/删除失败时会把 programId 写入
 * {@code ES_INDEX_RETRY}，但如果没有消费方，这个 Hash 只是「一条永远不会被读的日志」。
 * 本任务每 5 分钟重试一小批，成功即删除标记；失败则保留，下一轮继续。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SearchIndexRetryTask {

    /**
     * 单轮上限。ES 抖动时不要把同一批失败文档在短时间内反复打满。
     */
    private static final int BATCH_SIZE = 100;

    private static final String[] LOCK_KEYS = {"all"};

    private final SearchIndexService searchIndexService;
    private final RedisCache redisCache;
    private final ServiceLockTool serviceLockTool;
    private final MeterRegistry meterRegistry;

    private final ScheduledRoundRunner runner = ScheduledRoundRunner.create(
            "program-search-index-retry-task", Metrics.ES_INDEX_RETRY_TOTAL, this::metricRegistry);

    @PreDestroy
    public void shutdown() {
        runner.shutdown();
    }

    /**
     * 错开整点，避免与管理端批量写索引、其它定时任务撞在一起。
     */
    @Scheduled(cron = "42 2/5 * * * ?")
    public void retryFailedIndexes() {
        runner.submit(
                () -> serviceLockTool.getLock(LockType.Reentrant, ES_INDEX_RETRY_TASK_LOCK, LOCK_KEYS),
                "其它实例正在执行 ES 索引补偿，本轮跳过",
                this::retryPendingIndexes);
    }

    /**
     * 扫描待补偿的节目 id 并重新写入索引：成功的从重试集合移除，失败或非法条目保留到下一轮。
     */
    public void retryPendingIndexes() {
        RedisKeyBuild retryKey = RedisKeyBuild.createRedisKey(RedisKeyManage.ES_INDEX_RETRY);
        List<String> pendingIds = new ArrayList<>(BATCH_SIZE);
        redisCache.scanHash(retryKey, BATCH_SIZE, (programId, ignored) -> {
            if (pendingIds.size() >= BATCH_SIZE) {
                return false;
            }
            pendingIds.add(programId);
            return true;
        });
        if (pendingIds.isEmpty()) {
            BusinessMetrics.increment(meterRegistry, Metrics.ES_INDEX_RETRY_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_EMPTY);
            return;
        }
        int success = 0;
        int failed = 0;
        // 失败记录不从 hash 删除，留给下一轮继续重试；只有非法 id 才删，避免永远占住扫描窗口。
        for (String programIdText : pendingIds) {
            Long programId;
            try {
                programId = Long.parseLong(programIdText);
            } catch (NumberFormatException e) {
                log.error("ES 索引补偿记录非法，删除以避免死循环 programId : {}", programIdText);
                redisCache.delForHash(retryKey, programIdText);
                BusinessMetrics.increment(meterRegistry, Metrics.ES_INDEX_RETRY_TOTAL,
                        Metrics.RESULT, Metrics.RESULT_ERROR);
                failed++;
                continue;
            }
            if (searchIndexService.indexProgram(programId)) {
                success++;
                BusinessMetrics.increment(meterRegistry, Metrics.ES_INDEX_RETRY_TOTAL,
                        Metrics.RESULT, Metrics.RESULT_SUCCESS);
            } else {
                failed++;
                BusinessMetrics.increment(meterRegistry, Metrics.ES_INDEX_RETRY_TOTAL,
                        Metrics.RESULT, Metrics.RESULT_ERROR);
            }
        }
        log.info("ES 索引补偿完成 success : {} failed : {} scanned : {}", success, failed, pendingIds.size());
    }

    private MeterRegistry metricRegistry() {
        return meterRegistry;
    }
}
