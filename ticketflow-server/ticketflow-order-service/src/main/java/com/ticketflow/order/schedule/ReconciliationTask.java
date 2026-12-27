package com.ticketflow.order.schedule;

import cn.hutool.core.collection.CollectionUtil;
import com.alibaba.fastjson.JSON;
import com.ticketflow.contract.client.ProgramClient;
import com.ticketflow.api.ApiResponse;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.contract.dto.ProgramRecordTaskListDto;
import com.ticketflow.contract.dto.ProgramRecordTaskUpdateDto;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.order.enums.HandleStatus;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.redisson.lock.LockType;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.scheduling.ScheduledRoundRunner;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import com.ticketflow.order.service.order.OrderReconciliationService;
import com.ticketflow.util.DateUtils;
import com.ticketflow.contract.vo.ProgramRecordTaskVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static com.ticketflow.constant.DistributedLockConstants.RECONCILIATION_TASK_LOCK;

/**
 * Redis ↔ DB 数据对账定时任务（每 1 分钟执行一次，见 {@link #reconciliationTask()}）。
 * 扫描 ProgramRecordTask 中未处理的记录，补偿 DB 有单而 Redis 无流水的记录，
 * 并回滚 DISCARD_ORDER / PENDING 超时订单的 Redis 扣减，确保极端情况下座位数据最终一致。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReconciliationTask {

    private final OrderReconciliationService orderTaskService;
    private final ProgramClient programClient;
    private final RedisCache redisCache;
    private final MeterRegistry meterRegistry;
    private final ServiceLockTool serviceLockTool;
    private static final String[] LOCK_KEYS = {"all"};

    /** 单页对账任务条数：避免一次 Feign 拉回整表。 */
    private static final int PAGE_SIZE = 500;

    /**
     * 单轮最多翻多少页。积压超过这个量时本轮只处理前 5000 条，
     * 剩下的下一分钟继续——宁可慢一轮，也不让一次对账把堆和 Feign 响应打爆。
     */
    private static final int MAX_PAGES = 10;

    /** 对账记录主键游标的业务后缀（与节目维度无关，全局一条游标即可）。 */
    private static final String TASK_CURSOR_SUFFIX = "record_task";

    /** 游标保留时长：与对账记录的归档窗口一致，长期无记录时自然过期。 */
    private static final long CURSOR_TTL_SECONDS = 604800L;

    /**
     * 单轮执行骨架：单线程 + 不排队 + 多实例互斥 + 跳过记指标。
     * <p>
     * 为什么不用 {@code BusinessThreadPool}：那是业务异步任务共用的池子，尖峰期正它最满——
     * 而对账恰恰是尖峰之后最该跑的东西；池子满了会抛 {@code RejectedExecutionException}，
     * 那一轮对账就没了。详见 {@link ScheduledRoundRunner}。
     */
    private final ScheduledRoundRunner runner = ScheduledRoundRunner.create(
            "reconciliation-task", Metrics.RECONCILIATION_TASK_TOTAL, this::metricRegistry);

    /**
     * 停机时关闭对账专用线程并等待在途轮次结束。
     */
    @PreDestroy
    public void shutdown() {
        runner.shutdown();
    }

    // 对账任务每分钟执行一次：补偿 DB 有单而 Redis 无流水的记录，
    // 并回滚 DISCARD_ORDER 丢弃订单的 Redis 扣减
    /**
     * 每分钟对账轮次：多实例互斥（抢不到锁本轮跳过），
     * 补偿 DB 有单但 Redis 缺流水的记录，并回滚 DISCARD_ORDER 丢弃订单的 Redis 扣减。
     */
    @Scheduled(cron = "30 0/1 * * * ? ")
    public void reconciliationTask() {
        // 多实例互斥：对账扫的是同一批数据，补偿又是幂等的，所以多实例同时跑不会算错，
        // 但会把同一份库压力乘上实例数。同一个业务名 + 不等待（waitTime=0）的锁，
        // 语义就是"这轮已经有实例在跑了，我跳过"。
        runner.submit(
                () -> serviceLockTool.getLock(LockType.Reentrant, RECONCILIATION_TASK_LOCK, LOCK_KEYS),
                "其它实例正在执行对账，本轮跳过",
                this::reconcile);
    }

    private void reconcile() {
        long startMillis = System.currentTimeMillis();
        try {
            log.info("对账任务执行");
            ProgramRecordTaskListDto programRecordTaskListDto = new ProgramRecordTaskListDto();
            programRecordTaskListDto.setHandleStatus(HandleStatus.NO_HANDLE.getCode());
            programRecordTaskListDto.setCreateTime(DateUtils.addMinute(DateUtils.now(), -3));
            programRecordTaskListDto.setLimit(PAGE_SIZE);
            List<ProgramRecordTaskVo> programRecordTaskVoList = selectAllPendingTasks(programRecordTaskListDto);
            if (programRecordTaskVoList == null) {
                return;
            }
            // 触发源不依赖对账记录：先把已登记的待对账节目并入集合，再判断对账记录是否为空——
            // 否则低峰期无新订单时（常态）会提前 return，库存补偿永久失效（库存黑洞）。
            //
            // 只读 dirty-program，不做 keyspace SCAN 兜底：
            // DISCARD_ORDER / ORDER_CREATE_PENDING 的每个写入点
            // （DiscardRecorder、OrderCompensationService、
            // OrderMqService.writePendingOrder）都会调用 markProgramReconciliationDirty，
            // 所以需要补偿的 key 必然已在 dirty 集合里，全库 SCAN 只会增加无效开销。
            Set<Long> programIdSet = new HashSet<>();
            programIdSet.addAll(loadDirtyProgramIds());
            // 采样积压年龄：条数看不出"正在烂掉"，最老那条等了多久才看得出。
            sampleBacklogAge();

            Map<Long, Set<Long>> programTaskIds = new HashMap<>();
            if (CollectionUtil.isNotEmpty(programRecordTaskVoList)) {
                for (ProgramRecordTaskVo programRecordTaskVo : programRecordTaskVoList) {
                    programIdSet.add(programRecordTaskVo.getProgramId());
                    programTaskIds.computeIfAbsent(programRecordTaskVo.getProgramId(), k -> new HashSet<>())
                            .add(programRecordTaskVo.getId());
                }
            } else {
                log.warn("获取节目对账记录任务集合为空 dto : {}", JSON.toJSONString(programRecordTaskListDto));
                BusinessMetrics.increment(meterRegistry, Metrics.RECONCILIATION_TASK_TOTAL,
                        Metrics.RESULT, Metrics.RESULT_EMPTY);
            }

            if (programIdSet.isEmpty()) {
                return;
            }
            Set<Long> handledProgramRecordTaskIdSet = new HashSet<>();
            for (Long programId : programIdSet) {
                // 按节目隔离：单个节目的脏数据/超时不能让其余节目本轮全部停摆。
                try {
                    BusinessMetrics.increment(meterRegistry, Metrics.RECONCILIATION_COMPENSATE_TOTAL,
                            Metrics.RESULT, Metrics.RESULT_SUCCESS);
                    orderTaskService.reconciliationTask(programId);
                    orderTaskService.discardOrderCompensation(programId);
                    // PENDING 发送超时订单补偿：已建单则移除，未建单则回滚 Redis 座位
                    orderTaskService.pendingOrderCompensation(programId);
                    if (orderTaskService.isCompensationQueueEmpty(programId)) {
                        redisCache.delForHash(RedisKeyBuild.createRedisKey(
                                RedisKeyManage.PROGRAM_RECONCILIATION_DIRTY), String.valueOf(programId));
                    }
                    handledProgramRecordTaskIdSet.addAll(
                            programTaskIds.getOrDefault(programId, Set.of()));
                } catch (Exception e) {
                    BusinessMetrics.increment(meterRegistry, Metrics.RECONCILIATION_COMPENSATE_TOTAL,
                            Metrics.RESULT, Metrics.RESULT_ERROR);
                    log.error("节目对账补偿失败，继续处理其余节目 programId : {}", programId, e);
                }
            }
            // 按主键 id 精确更新，避免时间戳精度/时区导致误更
            if (CollectionUtil.isNotEmpty(handledProgramRecordTaskIdSet)) {
                ProgramRecordTaskUpdateDto programRecordTaskUpdateDto = new ProgramRecordTaskUpdateDto();
                programRecordTaskUpdateDto.setBeforeHandleStatus(HandleStatus.NO_HANDLE.getCode());
                programRecordTaskUpdateDto.setAfterHandleStatus(HandleStatus.YES_HANDLE.getCode());
                programRecordTaskUpdateDto.setIdSet(handledProgramRecordTaskIdSet);
                ApiResponse<Integer> updateApiResponse = programClient.update(programRecordTaskUpdateDto);
                if (!Objects.equals(updateApiResponse.getCode(), BaseCode.SUCCESS.getCode())) {
                    log.error("更新节目对账记录任务失败 dto : {} message: {}", JSON.toJSONString(programRecordTaskUpdateDto), updateApiResponse.getMessage());
                }
            }
            BusinessMetrics.increment(meterRegistry, Metrics.RECONCILIATION_TASK_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_SUCCESS);
        } catch (Exception e) {
            BusinessMetrics.increment(meterRegistry, Metrics.RECONCILIATION_TASK_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_ERROR);
            log.error("reconciliation task error", e);
        } finally {
            // 对账收敛耗时的 P99 是"现在是否健康"的直接答案：持续抬升说明积压或下游变慢
            BusinessMetrics.recordSeconds(meterRegistry, Metrics.RECONCILE_DURATION_SECONDS,
                    (System.currentTimeMillis() - startMillis) / 1000.0d);
        }
    }

    /**
     * 按主键游标分页拉取全部待处理对账记录。
     * <p>
     * 不用 offset 深分页：分片广播下 offset 越大，每个物理表都要先丢弃前 N 行。
     * 单轮翻页数封顶 {@link #MAX_PAGES}，积压更多时留下轮继续，避免一轮对账吃满内存。
     *
     * @return 对账记录；Feign 失败返回 null（调用方跳过本轮，不能把失败当成"没有待处理"）
     */
    private List<ProgramRecordTaskVo> selectAllPendingTasks(ProgramRecordTaskListDto programRecordTaskListDto) {
        List<ProgramRecordTaskVo> all = new ArrayList<>();
        // 游标必须跨轮持久化：若每轮都从 lastId=0 取前 MAX_PAGES×PAGE_SIZE 行，
        // 积压超过 5000 条时第 5001 条之后永远扫不到（后段饥饿），而每轮都在重扫前 5000 条白烧 Feign。
        // 与 OrderReconciliationService 的做法保持一致：Redis 里存主键游标，扫到末尾回绕。
        RedisKeyBuild cursorKey = RedisKeyBuild.createRedisKey(RedisKeyManage.RECONCILIATION_CURSOR, TASK_CURSOR_SUFFIX);
        long lastId = readCursor(cursorKey);
        for (int page = 0; page < MAX_PAGES; page++) {
            programRecordTaskListDto.setLastId(lastId);
            ApiResponse<List<ProgramRecordTaskVo>> listApiResponse = programClient.select(programRecordTaskListDto);
            if (!Objects.equals(listApiResponse.getCode(), BaseCode.SUCCESS.getCode())) {
                log.error("获取节目对账记录任务集合失败 dto : {} message: {}",
                        JSON.toJSONString(programRecordTaskListDto), listApiResponse.getMessage());
                return null;
            }
            List<ProgramRecordTaskVo> data = listApiResponse.getData();
            if (CollectionUtil.isEmpty(data)) {
                // 已经扫到末尾：游标回到 0，下一轮从最小的未处理记录重新开始。
                // 处理失败的记录仍是 handle_status=1，回绕后会再被扫到，不会丢数据。
                writeCursor(cursorKey, 0L);
                return all;
            }
            all.addAll(data);
            lastId = data.get(data.size() - 1).getId();
            writeCursor(cursorKey, lastId);
            if (data.size() < PAGE_SIZE) {
                writeCursor(cursorKey, 0L);
                return all;
            }
        }
        log.warn("对账记录单轮翻页达到上限 {} 页，剩余记录留待下一轮 dto : {}",
                MAX_PAGES, JSON.toJSONString(programRecordTaskListDto));
        return all;
    }

    private long readCursor(RedisKeyBuild cursorKey) {
        try {
            String value = redisCache.get(cursorKey, String.class);
            if (Objects.isNull(value) || value.isEmpty()) {
                return 0L;
            }
            return Long.parseLong(value);
        } catch (Exception e) {
            log.warn("读取对账记录游标失败，从 0 重新开始", e);
            return 0L;
        }
    }

    private void writeCursor(RedisKeyBuild cursorKey, long cursor) {
        try {
            redisCache.set(cursorKey, String.valueOf(cursor), CURSOR_TTL_SECONDS, TimeUnit.SECONDS);
        } catch (Exception e) {
            log.warn("写入对账记录游标失败，本轮结束后会重扫 cursor : {}", cursor, e);
        }
    }

    /**
     * 采样两个补偿队列里"最老一条"的年龄，写成 gauge。
     * <p>
     * 只看积压条数会漏掉最危险的情形：积压 1 条但已经等了 3 天。
     * 年龄是单调上升的——它一涨就说明这条永远处理不掉，而不是"量还没上来"。
     * <p>
     * 采样失败只记 debug（{@link BusinessMetrics#set} 本身吞异常），
     * 定时任务绝不能因为观测代码而失败。
     */
    private void sampleBacklogAge() {
        try {
            Map<String, String> dirtyProgramMap = redisCache.getAllMapForHash(
                    RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_RECONCILIATION_DIRTY), String.class);
            if (CollectionUtil.isEmpty(dirtyProgramMap)) {
                // 没有待对账节目 = 没有积压，年龄归零（而不是保留上一次的旧值）
                BusinessMetrics.set(meterRegistry, Metrics.COMPENSATE_BACKLOG_AGE_SECONDS, 0,
                        Metrics.KIND, Metrics.KIND_DISCARD);
                BusinessMetrics.set(meterRegistry, Metrics.COMPENSATE_BACKLOG_AGE_SECONDS, 0,
                        Metrics.KIND, Metrics.KIND_PENDING);
                return;
            }
            for (String programId : dirtyProgramMap.keySet()) {
                try {
                    Long id = Long.valueOf(programId);
                    sampleOldestAge(Metrics.KIND_DISCARD, RedisKeyManage.DISCARD_ORDER, id);
                    sampleOldestAge(Metrics.KIND_PENDING, RedisKeyManage.ORDER_CREATE_PENDING, id);
                } catch (NumberFormatException ignored) {
                    // 非法节目标记跳过（写入侧已校验，这里只防御历史脏数据）
                }
            }
        } catch (Exception e) {
            log.debug("采样补偿积压年龄失败（不影响对账）", e);
        }
    }

    /**
     * 取某个节目某个队列里最老一条的年龄，并更新对应 gauge（只保留全局最大值）。
     * <p>
     * 取列表头部一条：两个队列都是 {@code rightPush} 追加，头部即最老。
     * 只读 1 条而不是遍历整个列表——列表可能很长，而"最老一条"只需要一个元素。
     */
    private void sampleOldestAge(String kind, RedisKeyManage queueKey, Long programId) {
        try {
            RedisKeyBuild key = RedisKeyBuild.createRedisKey(queueKey, programId);
            Long size = redisCache.lenForList(key);
            if (size == null || size <= 0) {
                return;
            }
            // 只取头部 1 条：两个队列都是 rightPush 追加，头部即最老。
            // 不遍历整个列表——"最老一条"只需要一个元素，而列表本身可能很长。
            java.util.List<Object> head = redisCache.rangeForList(key, 0L, 0L, Object.class);
            if (CollectionUtil.isEmpty(head)) {
                return;
            }
            long ageSeconds = estimateAgeSeconds(head.get(0));
            if (ageSeconds <= 0) {
                return;
            }
            BusinessMetrics.set(meterRegistry, Metrics.COMPENSATE_BACKLOG_AGE_SECONDS, ageSeconds,
                    Metrics.KIND, kind);
        } catch (Exception e) {
            log.debug("采样队列最老记录年龄失败 kind : {} programId : {}", kind, programId, e);
        }
    }

    /**
     * 从队列元素算出它入队至今多少秒。
     * <p>
     * 元素带 {@code createdAt}（入队时写入的毫秒时间戳）。历史元素可能是没有该字段的旧 JSON，
     * 反序列化后为 null——此时**返回 0 表示"取不到"，gauge 保持上一个值**。
     * 宁可暂时不更新，也不要写一个假的 0 把真实积压抹平。
     */
    private long estimateAgeSeconds(Object element) {
        Long createdAt = null;
        if (element instanceof com.ticketflow.contract.domain.DiscardOrder discardOrder) {
            createdAt = discardOrder.getCreatedAt();
        } else if (element instanceof com.ticketflow.contract.domain.PendingOrder pendingOrder) {
            createdAt = pendingOrder.getCreatedAt();
        }
        if (createdAt == null || createdAt <= 0) {
            return 0L;
        }
        long ageMillis = System.currentTimeMillis() - createdAt;
        return ageMillis <= 0 ? 0L : ageMillis / 1000L;
    }

    /**
     * 登记过的待对账节目。读取失败时返回空集合，本轮跳过补偿。
     */
    private Set<Long> loadDirtyProgramIds() {
        Set<Long> result = new HashSet<>();
        try {
            Map<String, String> dirtyProgramMap = redisCache.getAllMapForHash(
                    RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_RECONCILIATION_DIRTY), String.class);
            if (CollectionUtil.isEmpty(dirtyProgramMap)) {
                return result;
            }
            for (String programId : dirtyProgramMap.keySet()) {
                try {
                    result.add(Long.valueOf(programId));
                } catch (NumberFormatException ignored) {
                    log.warn("忽略非法待对账节目标记 programId : {}", programId);
                }
            }
        } catch (Exception e) {
            // 读不到 dirty 集合 = 本轮没有触发源，只能等下一轮（对账记录那条路径仍然独立成立）
            log.warn("读取待对账节目集合失败，本轮跳过补偿", e);
        }
        return result;
    }

    /**
     * 只供 {@code this::metricRegistry} 用：字段初始化表达式里不能直接读 blank final 字段，
     * 方法引用把取值推迟到执行期，见 {@link ScheduledRoundRunner} 的延迟建池说明。
     */
    private MeterRegistry metricRegistry() {
        return meterRegistry;
    }
}