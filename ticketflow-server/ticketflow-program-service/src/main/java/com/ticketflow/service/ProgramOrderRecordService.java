package com.ticketflow.service;

import com.ticketflow.base.ThreadPoolFactory;
import com.ticketflow.entity.ProgramRecordTask;
import com.ticketflow.mapper.ProgramRecordTaskMapper;
import com.ticketflow.toolkit.UidGenerator;
import com.ticketflow.util.DateUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import jakarta.annotation.PreDestroy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.stream.Collectors;

/**
 * 下单后的节目对账记录任务。
 * <p>
 * 记录任务使用独立有界线程池：高频但必须落库，不能和通用业务池混用。
 * 饱和时 CallerRunsPolicy 会由下单线程亲自执行，形成背压而不是丢任务。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProgramOrderRecordService {

    private static final ThreadPoolExecutor PROGRAM_RECORD_TASK_EXECUTOR = ThreadPoolFactory.bulkhead(
            "program-record-task", 4, 16, 10000,
            new ThreadPoolExecutor.CallerRunsPolicy());
    private static final int BATCH_SIZE = 50;

    private final UidGenerator uidGenerator;
    private final ProgramRecordTaskMapper programRecordTaskMapper;
    private final ConcurrentLinkedQueue<ProgramRecordTask> pending = new ConcurrentLinkedQueue<>();

    public void submit(Long programId) {
        pending.add(build(programId));
        if (pending.size() >= BATCH_SIZE) {
            PROGRAM_RECORD_TASK_EXECUTOR.execute(this::flush);
        }
    }

    public void create(Long programId) {
        programRecordTaskMapper.insert(build(programId));
    }

    @Scheduled(fixedDelay = 100)
    public void flush() {
        List<ProgramRecordTask> batch = new ArrayList<>(BATCH_SIZE);
        ProgramRecordTask task;
        while (batch.size() < BATCH_SIZE && (task = pending.poll()) != null) {
            batch.add(task);
        }
        if (batch.isEmpty()) {
            return;
        }
        Map<Long, List<ProgramRecordTask>> byProgram = batch.stream()
                .collect(Collectors.groupingBy(ProgramRecordTask::getProgramId));
        for (List<ProgramRecordTask> programBatch : byProgram.values()) {
            try {
                programRecordTaskMapper.insertBatch(programBatch);
            } catch (Exception e) {
                // 批量 SQL 中任意一行失败会整批回滚，逐行重试把坏行隔离出来。
                for (ProgramRecordTask recordTask : programBatch) {
                    try {
                        programRecordTaskMapper.insert(recordTask);
                    } catch (Exception rowError) {
                        pending.add(recordTask);
                        log.warn("写入节目对账记录失败，已回放入队 programId : {}",
                                recordTask.getProgramId(), rowError);
                    }
                }
            }
        }
    }

    @PreDestroy
    void shutdown() {
        flush();
    }

    private ProgramRecordTask build(Long programId) {
        ProgramRecordTask programRecordTask = new ProgramRecordTask();
        programRecordTask.setId(uidGenerator.getUid());
        programRecordTask.setProgramId(programId);
        programRecordTask.setCreateTime(DateUtils.now());
        programRecordTask.setEditTime(DateUtils.now());
        return programRecordTask;
    }
}
