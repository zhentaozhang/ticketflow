package com.ticketflow.program.service.inventory;

import com.ticketflow.program.service.order.OrderCompensationService;

import cn.hutool.core.collection.CollectionUtil;
import com.ticketflow.contract.client.OrderClient;
import com.ticketflow.api.ApiResponse;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.contract.dto.OrderExistsDto;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.redisson.lock.LockType;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.scheduling.ScheduledRoundRunner;
import com.ticketflow.program.domain.OrphanLockCandidate;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static com.ticketflow.constant.DistributedLockConstants.PROGRAM_RECORD_ORPHAN_SCAN_LOCK;

/**
 * 孤儿锁座回收。
 * <p>
 * <b>问题边界</b>：{@code programDataCreateOrderResolution.lua} 扣减成功后，进程在「发 Kafka」之前
 * 被 kill（发布、OOM、节点回收），结果是：座位被本单锁定（owner 指向本单、avail=0）、余票已扣、限购计数已加，
 * 但<b>没有订单行、没有 Kafka 消息、没有 PENDING、没有 DISCARD_ORDER</b>。
 * 现有对账以 {@code OrderProgram} 为驱动，扫不到这种「什么都没留下」的情况；
 * 而锁座 TTL 跟随演出时间（可能数周），这段时间里这张座位卖不出去。
 * <p>
 * <b>唯一留下的痕迹</b>是 Lua 在同一个原子操作里写下的 {@code PROGRAM_RECORD[identifierId]}，
 * 它带 timestamp、票档金额变化和座位明细。本类就是这条痕迹的消费者。
 * <p>
 * <b>为什么不复用现有对账</b>：对账的方向是「DB 有、Redis 没有 → 补 Redis」，
 * 这里的方向恰好相反——「Redis 有、DB 没有 → 撤 Redis」。两者判据、动作、失败处理都不同，
 * 混在一起会让对账的幂等前提（以 DB 为准）失效。
 * <p>
 * <b>安全性</b>（任何一条不满足就不动）：
 * <ol>
 *   <li>流水必须超过阈值时间（关单 2min + 丢弃闸 20s + 消费重试上限 15s + 余量）；</li>
 *   <li>按 userId 点查订单，<b>查到就跳过</b>——正常在途订单交给现有对账；</li>
 *   <li>回滚走 {@code rollbackProgramCache}，它内部按 owner 校验，不是本单的座位不会被释放；</li>
 *   <li>连续失败超过上限才写 DISCARD_ORDER + 告警，避免把「暂时查不到」误判成孤儿。</li>
 * </ol>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RecordOrphanScanner {

    private static final String[] LOCK_KEYS = {"all"};

    /** 单轮最多处理的候选条数：宁可多跑几轮，也不让一次扫描把堆和 Redis 打满。 */
    private static final int MAX_CANDIDATES_PER_ROUND = 500;

    /** HSCAN 单次建议条数。 */
    private static final long HSCAN_COUNT = 500L;

    /** 单条流水连续失败多少次后转人工（写 DISCARD_ORDER 并告警）。 */
    private static final int MAX_ATTEMPTS_BEFORE_DISCARD = 3;

    private final RedisCache redisCache;
    private final OrderCompensationService compensationService;
    private final OrderClient orderClient;
    private final ServiceLockTool serviceLockTool;
    private final MeterRegistry meterRegistry;

    @Value("${ticketflow.order.orphan-reclaim.enabled:false}")
    private volatile boolean enabled = false;

    /**
     * 只统计不回收。开启回收前先以 dry-run 跑一段时间，看清「一天有多少条、年龄分布如何」，
     * 再决定是否真的动手——回收动作是不可逆的（座位被放回未售状态就可能被别人买走）。
     */
    @Value("${ticketflow.order.orphan-reclaim.dry-run:true}")
    private volatile boolean dryRun = true;

    /**
     * 判定为孤儿的年龄阈值（分钟）。
     * <p>
     * 下限推导：关单任务 2min（未支付订单会被取消并释放）→ 丢弃闸 20s（消费者主动丢弃延迟消息）
     * → 消费重试上限 15s → 再加余量。取 10 分钟：比最慢的正常路径还宽，
     * 又远小于「锁座 TTL = 演出时间」这种数量级，不会把正常在途订单误判成孤儿。
     */
    @Value("${ticketflow.order.orphan-reclaim.threshold-minutes:10}")
    private volatile long thresholdMinutes = 10L;

    /** 单节目白名单（逗号分隔），空表示全部节目；用于限定回收的节目范围。 */
    @Value("${ticketflow.order.orphan-reclaim.program-whitelist:}")
    private volatile String programWhitelist = "";

    // 轮次级指标用 ORPHAN_SCAN_ROUND_TOTAL，与单条裁决的 ORPHAN_RECLAIM_TOTAL 分开
    private final ScheduledRoundRunner runner = ScheduledRoundRunner.create(
            "program-record-orphan-scan", Metrics.ORPHAN_SCAN_ROUND_TOTAL, this::metricRegistry);

    /**
     * 停机时关闭孤儿锁座扫描专用线程并等待在途轮次结束。
     */
    @PreDestroy
    public void shutdown() {
        runner.shutdown();
    }

    /**
     * 每 5 分钟扫一轮。孤儿锁座不写任何 dirty 标记，只能按 key 反查，
     * 所以这里必须真的去 SCAN，而不能像对账那样从标记集合出发。
     * <p>
     * 秒位取 1：仓库里所有 cron 的秒位必须互不相同（见 {@code ScheduledTaskStaggerTest}），
     * 0 已被 TicketIssueReconcileTask 占用。
     */
    @Scheduled(cron = "1 2/5 * * * ?")
    public void scan() {
        if (!enabled) {
            return;
        }
        runner.submit(
                () -> serviceLockTool.getLock(LockType.Reentrant, PROGRAM_RECORD_ORPHAN_SCAN_LOCK, LOCK_KEYS),
                "其它实例正在执行孤儿锁座扫描，本轮跳过",
                this::scanRound);
    }

    /**
     * 同步执行一轮扫描（不含抢锁与线程池提交）。
     * <p>
     * 单独暴露给测试：{@link #scan()} 走 {@code ScheduledRoundRunner}（异步 + 抢锁），
     * 直接断言会变成"等异步任务"的脆弱测试。生产路径只经由 {@link #scan()} 调用它。
     */
    void scanOnce() {
        scanRound();
    }

    private void scanRound() {
        long now = System.currentTimeMillis();
        long thresholdMillis = TimeUnit.MINUTES.toMillis(Math.max(1L, thresholdMinutes));
        Set<Long> programIds = resolveProgramIds();
        if (CollectionUtil.isEmpty(programIds)) {
            BusinessMetrics.increment(meterRegistry, Metrics.ORPHAN_SCAN_ROUND_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_EMPTY);
            return;
        }
        int processed = 0;
        for (Long programId : programIds) {
            try {
                processed += scanProgram(programId, now, thresholdMillis);
            } catch (Exception e) {
                // 按节目隔离：单个节目的脏数据不能让其余节目本轮全部停摆
                BusinessMetrics.increment(meterRegistry, Metrics.ORPHAN_SCAN_ROUND_TOTAL,
                        Metrics.RESULT, Metrics.RESULT_ERROR);
                log.error("孤儿锁座扫描失败，继续处理其余节目 programId : {}", programId, e);
            }
            if (processed >= MAX_CANDIDATES_PER_ROUND) {
                log.info("孤儿锁座扫描达到单轮上限，剩余留待下一轮 processed : {}", processed);
                break;
            }
        }
        BusinessMetrics.increment(meterRegistry, Metrics.ORPHAN_SCAN_ROUND_TOTAL,
                Metrics.RESULT, Metrics.RESULT_SUCCESS);
    }

    /**
     * 扫描单个节目的流水 Hash。
     *
     * @return 本轮实际处理（判定 + 可能回收）的候选条数
     */
    private int scanProgram(Long programId, long now, long thresholdMillis) {
        RedisKeyBuild recordKey = RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_RECORD, programId);
        // 只把单轮上限内的候选读进内存；Feign/Redis 回滚放在游标关闭之后执行，
        // 绝不能在 HSCAN 的 connection callback 里做远程调用。
        List<Map.Entry<String, String>> records = new ArrayList<>(MAX_CANDIDATES_PER_ROUND);
        redisCache.scanHash(recordKey, HSCAN_COUNT, (identifierId, recordJson) -> {
            if (records.size() >= MAX_CANDIDATES_PER_ROUND) {
                return false;
            }
            records.add(Map.entry(identifierId, recordJson));
            return true;
        });
        int processed = 0;
        for (Map.Entry<String, String> entry : records) {
            OrphanLockCandidate candidate = OrphanLockCandidate.parse(programId, entry.getKey(), entry.getValue());
            if (candidate == null || !candidate.isReclaimable()) {
                // 缺少 orderNumber/userId 的旧格式流水一律不动
                continue;
            }
            if (now - candidate.getTimestamp() < thresholdMillis) {
                // 还在正常窗口内：订单可能正在建
                continue;
            }
            processed++;
            handleCandidate(candidate, recordKey);
            if (processed >= MAX_CANDIDATES_PER_ROUND) {
                break;
            }
        }
        return processed;
    }

    /**
     * 单条候选的裁决与回收。
     */
    private void handleCandidate(OrphanLockCandidate candidate, RedisKeyBuild recordKey) {
        if (orderExists(candidate)) {
            // 订单已建：正常在途/已完成，交给现有对账，不动
            BusinessMetrics.increment(meterRegistry, Metrics.ORPHAN_RECLAIM_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_SKIPPED);
            return;
        }
        long ageSeconds = (System.currentTimeMillis() - candidate.getTimestamp()) / 1000L;
        BusinessMetrics.recordSeconds(meterRegistry, Metrics.ORPHAN_LOCK_AGE_SECONDS, ageSeconds);
        if (dryRun) {
            // dry-run 只统计不动作。这里必须打出足够的信息，才能人工核对「这条是不是真孤儿」
            log.warn("[DRY-RUN] 疑似孤儿锁座 programId : {} orderNumber : {} userId : {} ageSeconds : {} seats : {}",
                    candidate.getProgramId(), candidate.getOrderNumber(), candidate.getUserId(), ageSeconds,
                    candidate.getTicketCategorySeats().size());
            BusinessMetrics.increment(meterRegistry, Metrics.ORPHAN_RECLAIM_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_DRY_RUN);
            return;
        }
        try {
            compensationService.rollbackProgramCache(
                    candidate.getProgramId(), candidate.getOrderNumber(),
                    toSeatVoList(candidate), com.ticketflow.enums.OrderStatus.CANCEL);
            // 限购计数是本单在 Lua 里加上的，回收座位时必须一并退回：
            // 否则用户额度会在 ACCOUNT_ORDER_COUNT 的 TTL 内被永久占用，重复下单被 50009 拒。
            compensationService.rollbackAccountLimit(candidate.getUserId(), candidate.getProgramId(),
                    candidate.getTicketCategorySeats().stream()
                            .mapToInt(seats -> seats.getSeatIds().size()).sum());
            // 回滚成功才删流水：删早了就没法重试，删晚了会在下一轮被当成新孤儿重复处理
            redisCache.delForHash(recordKey, candidate.getIdentifierId());
            BusinessMetrics.increment(meterRegistry, Metrics.ORPHAN_RECLAIM_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_SUCCESS);
            log.warn("孤儿锁座已回收 programId : {} orderNumber : {} userId : {} ageSeconds : {}",
                    candidate.getProgramId(), candidate.getOrderNumber(), candidate.getUserId(), ageSeconds);
        } catch (Exception e) {
            BusinessMetrics.increment(meterRegistry, Metrics.ORPHAN_RECLAIM_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_ERROR);
            long attempts = increaseAttempt(candidate);
            log.error("孤儿锁座回收失败 programId : {} orderNumber : {} attempts : {}",
                    candidate.getProgramId(), candidate.getOrderNumber(), attempts, e);
            if (attempts >= MAX_ATTEMPTS_BEFORE_DISCARD) {
                // 连续失败：转人工。写 DISCARD_ORDER 让现有对账/补偿链路也能看到它，
                // 而不是只在这个扫描器里无限重试。
                markForManualHandling(candidate, e);
            }
        }
    }

    /**
     * 订单是否已存在。
     * <p>
     * 走 order-service 的内部接口：{@code d_order} 在订单库里，program-service 连不上，
     * 也不应该为了一个只读判断去连第二个 ShardingSphere 数据源。
     * <p>
     * <b>查询失败按「存在」处理</b>：查不到就回收是不可接受的——那会把一张正常订单的座位放回可售池，
     * 等于超卖。宁可留一条锁座等下一轮，也不能猜。
     */
    private boolean orderExists(OrphanLockCandidate candidate) {
        try {
            OrderExistsDto dto = new OrderExistsDto();
            dto.setUserId(candidate.getUserId());
            dto.setOrderNumber(candidate.getOrderNumber());
            ApiResponse<Boolean> response = orderClient.exists(dto);
            if (response == null || !Objects.equals(response.getCode(), com.ticketflow.enums.BaseCode.SUCCESS.getCode())
                    || response.getData() == null) {
                log.warn("查询订单是否存在失败，按存在处理（不回收） orderNumber : {} response : {}",
                        candidate.getOrderNumber(), response);
                return true;
            }
            return Boolean.TRUE.equals(response.getData());
        } catch (Exception e) {
            log.warn("查询订单是否存在异常，按存在处理（不回收） orderNumber : {}",
                    candidate.getOrderNumber(), e);
            return true;
        }
    }

    /**
     * 把候选转成回滚脚本需要的座位结构。
     */
    private List<com.ticketflow.contract.vo.SeatVo> toSeatVoList(OrphanLockCandidate candidate) {
        List<com.ticketflow.contract.vo.SeatVo> seatVoList = new ArrayList<>();
        for (OrphanLockCandidate.TicketCategorySeats categorySeats : candidate.getTicketCategorySeats()) {
            for (Long seatId : categorySeats.getSeatIds()) {
                com.ticketflow.contract.vo.SeatVo seatVo = new com.ticketflow.contract.vo.SeatVo();
                seatVo.setId(seatId);
                seatVo.setProgramId(candidate.getProgramId());
                seatVo.setTicketCategoryId(categorySeats.getTicketCategoryId());
                seatVoList.add(seatVo);
            }
        }
        return seatVoList;
    }

    /**
     * 累计单条流水的失败次数（放在 Redis，多实例共享）。
     * <p>
     * 用 INCR 而不是 list：这里只需要一个计数，list 会一直长，且 LEN 与业务语义无关。
     */
    private long increaseAttempt(OrphanLockCandidate candidate) {
        try {
            RedisKeyBuild key = RedisKeyBuild.createRedisKey(RedisKeyManage.ORPHAN_RECLAIM_ATTEMPT,
                    candidate.getProgramId(), candidate.getOrderNumber());
            Long value = redisCache.increment(key, 1L);
            redisCache.expire(key, 1, TimeUnit.DAYS);
            return value == null ? 1L : value;
        } catch (Exception e) {
            log.warn("累计孤儿回收失败次数失败 orderNumber : {}", candidate.getOrderNumber(), e);
            return 1L;
        }
    }

    /**
     * 连续失败转人工。
     * <p>
     * 刻意<b>不写 DISCARD_ORDER</b>：那条队列的消费者（{@code OrderReconciliationService#discardOrderCompensation}）
     * 拿的是完整 {@code OrderCreateMq}（含购票人列表、票档数量、orderVersion），
     * 而我们这里只有 orderNumber/userId/座位 id。硬塞一条残缺记录进去，只会让对账链路
     * 解析失败或做出错误裁决。
     * <p>
     * 所以这里只做两件事：把 {@code result=dead} 打到指标上（配告警），
     * 并保留 PROGRAM_RECORD 里的流水——它是人工排查的唯一线索。
     * 下一轮扫描仍会重试；重试次数用尽只是「不再自动升级」，不是「不再处理」。
     */
    private void markForManualHandling(OrphanLockCandidate candidate, Exception cause) {
        log.error("孤儿锁座回收连续失败，转人工 programId : {} orderNumber : {} userId : {}",
                candidate.getProgramId(), candidate.getOrderNumber(), candidate.getUserId(), cause);
        BusinessMetrics.increment(meterRegistry, Metrics.ORPHAN_RECLAIM_TOTAL,
                Metrics.RESULT, Metrics.RESULT_DEAD);
    }

    /**
     * 节目发现：SCAN {@code *d_mai_program_record_*}。
     * <p>
     * 孤儿锁座不写任何 dirty 标记，只能按 key 反查。SCAN 而不是 KEYS：后者会阻塞 Redis 主线程。
     * 白名单非空时只处理白名单内的节目。
     */
    private Set<Long> resolveProgramIds() {
        Set<Long> programIds = new java.util.HashSet<>();
        if (programWhitelist != null && !programWhitelist.isBlank()) {
            for (String item : programWhitelist.split(",")) {
                String trimmed = item.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                try {
                    programIds.add(Long.valueOf(trimmed));
                } catch (NumberFormatException e) {
                    log.warn("孤儿锁座白名单含非法节目 id : {}", trimmed);
                }
            }
            return programIds;
        }
        String pattern = "*" + RedisKeyManage.PROGRAM_RECORD.getKey().replace("%s", "*");
        List<String> keys;
        try {
            keys = redisCache.scan(pattern, 1000);
        } catch (Exception e) {
            log.error("扫描节目流水 key 失败 pattern : {}", pattern, e);
            return programIds;
        }
        if (CollectionUtil.isEmpty(keys)) {
            return programIds;
        }
        for (String key : keys) {
            int idx = key.lastIndexOf('_');
            if (idx <= 0 || idx >= key.length() - 1) {
                continue;
            }
            try {
                programIds.add(Long.valueOf(key.substring(idx + 1)));
            } catch (NumberFormatException ignored) {
                // 非数字后缀的 key 忽略
            }
        }
        return programIds;
    }

    private MeterRegistry metricRegistry() {
        return meterRegistry;
    }

    /**
     * 只供测试：跳过 @Value 注入直接设置配置。
     */
    void configure(boolean enabled, boolean dryRun, long thresholdMinutes, String whitelist) {
        this.enabled = enabled;
        this.dryRun = dryRun;
        this.thresholdMinutes = thresholdMinutes;
        this.programWhitelist = Objects.requireNonNullElse(whitelist, "");
    }
}
