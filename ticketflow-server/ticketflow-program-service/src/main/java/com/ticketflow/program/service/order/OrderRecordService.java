package com.ticketflow.program.service.order;

import com.ticketflow.threadpool.ThreadPoolFactory;
import com.ticketflow.program.entity.ProgramRecordTask;
import com.ticketflow.program.mapper.ProgramRecordTaskMapper;
import com.ticketflow.idgenerator.UidGenerator;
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
public class OrderRecordService {

    private static final ThreadPoolExecutor PROGRAM_RECORD_TASK_EXECUTOR = ThreadPoolFactory.bulkhead(
            "program-record-task", 4, 16, 10000,
            new ThreadPoolExecutor.CallerRunsPolicy());
    private static final int BATCH_SIZE = 50;

    /** 停机刷写的最大轮数：防止 flush 持续失败时停机被无限拖长。 */
    private static final int MAX_FLUSH_ROUNDS_AT_SHUTDOWN = 200;

    private final UidGenerator uidGenerator;
    private final ProgramRecordTaskMapper programRecordTaskMapper;
    private final ConcurrentLinkedQueue<ProgramRecordTask> pending = new ConcurrentLinkedQueue<>();

    /**
     * 记录一次"该节目需要被对账"的触发。
     * <p>
     * 只入内存队列，不在这里落库：下单热路径不能多一次 DB 往返。
     * 攒满一批立即异步刷一次，不足一批的由 {@link #flush()} 的定时任务兜底。
     */
    public void submit(Long programId) {
        pending.add(build(programId));
        if (pending.size() >= BATCH_SIZE) {
            PROGRAM_RECORD_TASK_EXECUTOR.execute(this::flush);
        }
    }

    /**
     * 立即落库一条节目对账记录任务（同步插入，不走内存队列）。
     *
     * @param programId 节目 id
     */
    public void create(Long programId) {
        programRecordTaskMapper.insert(build(programId));
    }

    /**
     * 批量落库。由定时任务（100ms）与队列阈值两条路径触发，可能与定时线程并发执行，
     * 因此每轮只 poll 自己这一批、按节目分组写入，不依赖调用方串行。
     */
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

    /**
     * 停机收尾：把队列里剩下的记录全部刷下去。
     * <p>
     * 停机时必须循环刷到队列清空：只调一次 {@code flush()}（一批 50 条）而队列上限 10000 时，
     * 剩下的记录会被直接丢弃，而这批记录正是"这单需要被对账"的触发源。
     * <p>
     * <b>刻意不 shutdown 执行池</b>：{@code PROGRAM_RECORD_TASK_EXECUTOR} 是 static final，
     * 关掉之后同一 JVM 里任何新上下文（测试刷新、热重启）的 {@code submit()} 都会抛
     * RejectedExecutionException，直接打挂下单链路。进程退出时的池停机由
     * {@code ThreadPoolFactory} 注册的 JVM hook 负责，这里只负责把内存里的记录落库。
     */
    @PreDestroy
    void shutdown() {
        int rounds = 0;
        try {
            while (!pending.isEmpty() && rounds < MAX_FLUSH_ROUNDS_AT_SHUTDOWN) {
                flush();
                rounds++;
            }
        } catch (Exception e) {
            log.error("停机刷写节目对账记录失败，残留 {} 条需人工核对", pending.size(), e);
        }
        if (!pending.isEmpty()) {
            log.error("停机仍有 {} 条节目对账记录未落库，已放弃（需人工核对）", pending.size());
        }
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