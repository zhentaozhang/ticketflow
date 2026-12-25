package com.ticketflow.order.service.order;

import cn.hutool.core.collection.CollectionUtil;
import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.contract.client.ProgramClient;
import com.ticketflow.api.ApiResponse;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.contract.domain.ProgramInventoryProjectionEvent;
import com.ticketflow.order.entity.Order;
import com.ticketflow.order.service.domain.OrderProgramSyncRecord;
import com.ticketflow.order.service.domain.ProgramSyncPayload;
import com.ticketflow.contract.dto.ProgramOperateDataDto;
import com.ticketflow.contract.dto.SeatSellStatusDto;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.ProgramOrderVersion;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.order.mapper.OrderProgramSyncMapper;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.util.DateUtils;
import com.ticketflow.contract.vo.SeatSellStatusVo;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * 节目数据同步（支付/取消后把节目服务 DB 收敛到目标状态）。
 * <p>
 * <b>它解决的闭环缺口</b>：支付/取消链路里，Redis（座位位图 + 余票）由 Lua 原子收敛，
 * 但节目服务 DB 是<b>派生数据</b>，只在事务外"尽力而为"地推一次 Feign——失败只打一行日志。
 * 进程重启、网络抖动、节目服务瞬时不可用，都会让 DB 与 Redis 永久分叉，
 * 而"DB 脏"不会自己变干净。这里把这份"必须完成但一定不能拖垮主流程"的工作收进
 * 独立 outbox 表 {@code d_order_program_sync}，由本地事务保证"状态改了必然入队"，
 * 再由定时任务负责最终送达。
 * <p>
 * <b>三条不可违反的规则</b>：
 * <ol>
 *   <li><b>只重放幂等的 Lua。</b> 当前 Lua 以 owner 归属与 avail/sold 位图状态判重，
 *       重复执行不会二次回补余票；outbox 才能在 Redis 未收敛时主动补跑反向同步。
 *       无条件的 HINCRBY 脚本不得重放。</li>
 *   <li><b>Redis 先于 DB。</b> Redis 是权威源，它没收敛就绝不允许把 DB 推到前面——
 *       否则 DB 会写进 Redis 尚未承认的状态。未收敛一律退避重试。</li>
 *   <li><b>"失败"要先复核。</b> 推送超时可能只是响应丢了，DB 其实已经改成功。
 *       直接重推会撞上节目服务的 LOCK 守卫（幂等，安全），但会白耗一轮重试和一次告警，
 *       所以先用座位状态查询把"已生效"和"没生效"分开。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderProgramSyncService {

    /**
     * 最多尝试次数（含首次）。耗尽后转死信转人工——不无限重试，
     * 因为反复失败的通常是"数据本身不对"（座位被篡改、节目已下线），重试解决不了。
     */
    private static final int MAX_ATTEMPTS = 6;

    /**
     * 单批条数。原值 50 + 每分钟 1 轮 = 最多 50 条/分钟，
     * 而压测里取消高峰是每分钟上万条，outbox 会以三个数量级的差距堆积
     * （长跑后实测 pending 40,081 行）。
     */
    private static final int BATCH_SIZE = 200;

    /** 单轮最多占用时长：到点就让出调度线程，下一分钟继续，避免一次吃满。 */
    private static final long DRAIN_BUDGET_MS = 5_000L;

    /** 单轮最多翻几批，兜底防止死循环。 */
    private static final int MAX_BATCHES_PER_RUN = 50;

    /**
     * 差异扫描的批大小。和上面的排空批量分开：
     * 扫描只是「发现异常并上报」，不需要放大，固定 50 条一批。
     */
    private static final int SCAN_BATCH_SIZE = 50;

    /**
     * 首次重试间隔（秒），之后按 2 的幂退避，封顶 10 分钟。
     */
    private static final long BASE_BACKOFF_SECONDS = 30L;
    private static final long MAX_BACKOFF_SECONDS = 600L;

    /**
     * 差异扫描的时间窗（分钟）：只看最近这段时间内变成终态的订单。
     * 窗口内更早的历史存量（没有 payload，无法自动重放）留给人工核对，避免任务被历史数据淹掉。
     */
    private static final int UNSYNCED_SCAN_WINDOW_MINUTES = 120;

    /**
     * 失败原因列宽（d_order_program_sync.error varchar(500)）。
     */
    private static final int ERROR_MAX_LENGTH = 500;

    private final OrderProgramSyncMapper orderProgramSyncMapper;
    private final OrderMapper orderMapper;
    private final ProgramClient programClient;
    private final RedisCache redisCache;
    private final OrderProgramCacheReverseService orderProgramCacheReverseService;
    private final MeterRegistry meterRegistry;

    /** 库存投影事件通道：LOCK outbox 兜底重发用；单测未注入时走退避重试。 */
    @Autowired(required = false)
    private KafkaTemplate<String, String> kafkaTemplate;

    @Value("${ticketflow.order.inventory-projection-topic:ticketflow-program_inventory_projection}")
    private String inventoryProjectionTopic = "ticketflow-program_inventory_projection";
    /**
     * 事务提交后的第一次推送（由 {@code OrderService.updateOrderRelatedData} 的 afterCommit 调用）。
     * <p>
     * 这里仍然只做"尽力而为 + 立即登记失败原因"：调用方已经不在事务里，抛异常没有意义，
     * 失败的行留在 outbox 里由定时任务继续推进。
     *
     * @param payload 事务内从订单行构造的 payload
     */
    public void flushAfterCommit(ProgramSyncPayload payload) {
        if (Objects.isNull(payload) || Objects.isNull(payload.getOrderNumber())) {
            return;
        }
        Long orderNumber = payload.getOrderNumber();
        try {
            // 规则 2：Redis 还没收敛就不许推进 DB
            Convergence convergence = ensureRedisConverged(payload);
            if (convergence == Convergence.OCCUPIED_ELSEWHERE) {
                // 座位已被另一个订单占用：反向同步不可能成功，也不需要再做任何事
                markDone(orderNumber);
                record(Metrics.RESULT_OCCUPIED);
                log.info("节目数据无需同步：座位已被其它订单占用 orderNumber : {} programId : {} sellStatus : {}",
                        orderNumber, payload.getProgramId(), payload.getSellStatus());
                return;
            }
            if (convergence != Convergence.CONVERGED) {
                log.warn("节目数据同步延后：Redis 尚未收敛，交由重试任务推进 orderNumber : {} programId : {} sellStatus : {}",
                        orderNumber, payload.getProgramId(), payload.getSellStatus());
                retryOrDead(orderNumber, 1, "redis_not_converged");
                record(Metrics.RESULT_NOT_CONVERGED);
                return;
            }
            if (pushProgramData(payload)) {
                markDone(orderNumber);
                record(Metrics.RESULT_SUCCESS);
                return;
            }
            // 规则 3：先复核，再决定是"已生效"还是"真失败"
            if (programApplied(payload)) {
                markDone(orderNumber);
                record(Metrics.RESULT_VERIFIED);
                log.info("节目数据同步复核通过（推送响应丢失，DB 已生效）orderNumber : {}", orderNumber);
                return;
            }
            retryOrDead(orderNumber, 1, "operate_program_data_failed");
            record(Metrics.RESULT_RETRY);
        } catch (Exception e) {
            // 事务已提交，这里绝不能把异常抛回调用方
            log.error("节目数据同步异常，已排入重试 orderNumber : {}", orderNumber, e);
            retryOrDead(orderNumber, 1, e.getMessage());
            record(Metrics.RESULT_ERROR);
        }
    }

    /**
     * 定时任务入口：扫到期的待同步记录并逐条推进。
     *
     * @return 本轮已收敛（含复核通过）的条数
     */
    public int syncDueOrders() {
        long deadline = System.currentTimeMillis() + DRAIN_BUDGET_MS;
        int settled = 0;
        for (int round = 0; round < MAX_BATCHES_PER_RUN; round++) {
            if (System.currentTimeMillis() >= deadline) {
                break;
            }
            List<OrderProgramSyncRecord> recordList =
                    orderProgramSyncMapper.selectDue(DateUtils.now(), BATCH_SIZE);
            if (CollectionUtil.isEmpty(recordList)) {
                break;
            }
            int settledInRound = 0;
            List<ProjectionResendTask> projectionTasks = new ArrayList<>();
            for (OrderProgramSyncRecord record : recordList) {
                ProgramInventoryProjectionEvent projectionEvent = parseProjectionEvent(record.getPayload());
                if (Objects.nonNull(projectionEvent)) {
                    int attempted = Objects.isNull(record.getAttempts()) ? 0 : record.getAttempts();
                    projectionTasks.add(new ProjectionResendTask(record.getOrderNumber(), attempted, projectionEvent));
                    continue;
                }
                try {
                    if (syncOne(record)) {
                        settledInRound++;
                    }
                } catch (Exception e) {
                    // 单条异常不影响后续；这条会留在 outbox 里等下一轮（next_time 未变，可能仍到期）
                    log.error("节目数据同步单条处理异常 orderNumber : {}", record.getOrderNumber(), e);
                    record(Metrics.RESULT_ERROR);
                }
            }
            if (!projectionTasks.isEmpty()) {
                settledInRound += resendProjectionBatch(projectionTasks);
            }
            settled += settledInRound;
            // 这一批一条都没收敛：说明全在退避或持续失败，继续翻批只会空转
            if (settledInRound == 0) {
                break;
            }
            // 没取满说明到期队列已空
            if (recordList.size() < BATCH_SIZE) {
                break;
            }
        }
        return settled;
    }

    /**
     * 差异扫描：找"已经终态、却从未登记同步"的 V2 订单。
     * <p>
     * 正常链路里不存在这样的行（入队和状态 CAS 在同一个事务里）。真出现了说明有写路径绕过了 outbox，
     * 而这些行没有 payload，无法自动重放——只上报，交人工按订单核对节目服务 DB。
     *
     * @return 本轮发现的可疑订单数
     */
    public int scanTerminalWithoutSync() {
        Date now = DateUtils.now();
        Date from = DateUtils.addMinute(now, -UNSYNCED_SCAN_WINDOW_MINUTES);
        List<Long> orderNumberList = orderProgramSyncMapper.selectTerminalWithoutSync(
                ProgramOrderVersion.V2_VERSION.getValue(), from, now, SCAN_BATCH_SIZE);
        if (CollectionUtil.isEmpty(orderNumberList)) {
            return 0;
        }
        for (Long orderNumber : orderNumberList) {
            record(Metrics.RESULT_UNSYNCED);
        }
        log.error("发现 {} 笔终态订单未登记节目数据同步（缺 payload 无法自动重放，需人工核对节目服务 DB）orderNumberList : {}",
                orderNumberList.size(), orderNumberList);
        return orderNumberList.size();
    }

    /**
     * 解析 LOCK 库存投影事件（新事件通道），不是该格式时返回 null。
     */
    private ProgramInventoryProjectionEvent parseProjectionEvent(String payload) {
        if (Objects.isNull(payload) || !payload.contains("\"targetLockStatus\"")) {
            return null;
        }
        try {
            ProgramInventoryProjectionEvent event =
                    JSON.parseObject(payload, ProgramInventoryProjectionEvent.class);
            if (Objects.isNull(event) || Objects.isNull(event.getOrderNumber())
                    || Objects.isNull(event.getTargetLockStatus())) {
                return null;
            }
            return event;
        } catch (Exception e) {
            log.warn("库存投影事件 payload 解析失败，按损坏 payload 处理 payload : {}", payload, e);
            return null;
        }
    }

    /**
     * LOCK 库存投影事件批量兜底补发：一次发送整批并共享 500ms 等待窗口，成功项批量标记已同步。
     */
    private int resendProjectionBatch(List<ProjectionResendTask> tasks) {
        if (Objects.isNull(kafkaTemplate)) {
            for (ProjectionResendTask task : tasks) {
                retryOrDead(task.orderNumber(), task.attemptedTimes() + 1, "projection_kafka_template_missing");
                record(Metrics.RESULT_RETRY);
            }
            return 0;
        }
        List<CompletableFuture<?>> futures = new ArrayList<>(tasks.size());
        for (ProjectionResendTask task : tasks) {
            try {
                futures.add(kafkaTemplate.send(inventoryProjectionTopic,
                        String.valueOf(task.event().getProgramId()), JSON.toJSONString(task.event())));
            } catch (Exception e) {
                futures.add(CompletableFuture.failedFuture(e));
            }
        }
        long deadline = System.currentTimeMillis() + 500L;
        List<Long> succeededOrderNumbers = new ArrayList<>();
        List<ProjectionResendTask> failedTasks = new ArrayList<>();
        for (int i = 0; i < tasks.size(); i++) {
            ProjectionResendTask task = tasks.get(i);
            try {
                CompletableFuture<?> future = futures.get(i);
                long remaining = deadline - System.currentTimeMillis();
                if (remaining > 0) {
                    future.get(remaining, TimeUnit.MILLISECONDS);
                } else if (future.isDone()) {
                    future.get();
                } else {
                    throw new IllegalStateException("projection resend timeout");
                }
                succeededOrderNumbers.add(task.orderNumber());
            } catch (Exception e) {
                log.warn("库存投影事件兜底补发失败 orderNumber : {}", task.orderNumber(), e);
                failedTasks.add(task);
            }
        }
        int settled = 0;
        if (!succeededOrderNumbers.isEmpty()) {
            try {
                orderProgramSyncMapper.markDoneBatch(succeededOrderNumbers);
                settled = succeededOrderNumbers.size();
                for (Long orderNumber : succeededOrderNumbers) {
                    record(Metrics.RESULT_SUCCESS);
                }
            } catch (Exception e) {
                log.warn("批量标记 outbox 已发送失败，后续由定时任务幂等补发 count : {}",
                        succeededOrderNumbers.size(), e);
                for (ProjectionResendTask task : tasks) {
                    if (succeededOrderNumbers.contains(task.orderNumber())) {
                        failedTasks.add(task);
                    }
                }
            }
        }
        for (ProjectionResendTask task : failedTasks) {
            retryOrDead(task.orderNumber(), task.attemptedTimes() + 1, "projection_event_resend_failed");
            record(Metrics.RESULT_RETRY);
        }
        return settled;
    }

    /**
     * 推进一条 outbox 记录。
     *
     * @return true=已收敛（推送成功或复核确认已生效）
     */
    private boolean syncOne(OrderProgramSyncRecord record) {
        Long orderNumber = record.getOrderNumber();
        int attemptedTimes = Objects.isNull(record.getAttempts()) ? 0 : record.getAttempts();
        ProgramSyncPayload payload = parsePayload(record.getPayload());
        if (Objects.isNull(payload)) {
            // payload 损坏：没有任何可重放的内容，直接死信，别让它每轮都空转
            orderProgramSyncMapper.markDead(orderNumber, attemptedTimes, "payload 无法解析");
            record(Metrics.RESULT_DEAD);
            log.error("节目数据同步 payload 无法解析，转人工处理 orderNumber : {} payload : {}",
                    orderNumber, record.getPayload());
            return false;
        }
        // 规则 2：Redis 未收敛 → 拒绝推进 DB
        Convergence convergence = ensureRedisConverged(payload);
        if (convergence == Convergence.OCCUPIED_ELSEWHERE) {
            markDone(orderNumber);
            record(Metrics.RESULT_OCCUPIED);
            log.info("节目数据无需同步：座位已被其它订单占用 orderNumber : {}", orderNumber);
            return true;
        }
        if (convergence != Convergence.CONVERGED) {
            retryOrDead(orderNumber, attemptedTimes + 1, "redis_not_converged");
            record(Metrics.RESULT_NOT_CONVERGED);
            return false;
        }
        if (pushProgramData(payload)) {
            markDone(orderNumber);
            record(Metrics.RESULT_SUCCESS);
            return true;
        }
        // 规则 3：复核；节目服务对重复执行是幂等的（V2 只在 LOCK 状态才改），
        // 所以"推成功但响应丢"会在下一次推送里被守卫挡住——先用状态查询把它认出来。
        if (programApplied(payload)) {
            markDone(orderNumber);
            record(Metrics.RESULT_VERIFIED);
            log.info("节目数据同步复核通过（推送响应丢失，DB 已生效）orderNumber : {}", orderNumber);
            return true;
        }
        retryOrDead(orderNumber, attemptedTimes + 1, "operate_program_data_failed");
        record(Metrics.RESULT_RETRY);
        return false;
    }

    /**
     * Redis 相对目标状态的收敛判定结果。
     * <p>
     * 必须区分三种情形，不能用 boolean：
     * <ul>
     *   <li>{@link #CONVERGED} —— 可以推进节目 DB；</li>
     *   <li>{@link #NOT_CONVERGED} —— 反向 Lua 还没生效，退避重试；</li>
     *   <li>{@link #OCCUPIED_ELSEWHERE} —— 座位已被另一个订单占用（抢票场景里"取消时座位刚好被别人买走"
     *       是完全正常的业务结果）。这种情况下反向同步永远不可能成功，按"未收敛"重试只会把每次正常
     *       业务都变成 6 次 Feign 调用 + 一轮退避，最后进死信等人工。正确语义是"无需同步"。</li>
     * </ul>
     */
    private enum Convergence { CONVERGED, NOT_CONVERGED, OCCUPIED_ELSEWHERE }

    /**
     * Redis 是否已经收敛到目标状态：
     * 目标座位的 owner 不再指向本单，且 avail/sold 位图符合目标（支付：sold=1、avail=0；
     * 取消/退款：avail=1、sold=0）。
     * <p>
     * 如果 denseIndex、位图和 owner 缓存都缺失，说明 Redis 缓存已经过期/被清理，而不是 Lua 未执行。
     * 这时允许继续推进节目 DB：DB 是派生投影，缓存重建时会从 DB 读取最新状态。
     * 如果 owner 仍指向当前订单，或位图状态不符，则说明反向同步尚未完成，必须重试。
     * <p>
     * 逐座位读取 owner/位图而不是 multiGet：{@code multiGetForHash} 会丢掉 null 位（且首个元素为 null 时直接返回空列表），
     * 用它判断“某座位是否仍归本单”会漏判。
     */
    private Convergence redisConverged(ProgramSyncPayload payload) {
        Map<Long, List<Long>> ticketCategorySeatMap = payload.getTicketCategorySeatMap();
        Integer sellStatus = payload.getSellStatus();
        if (Objects.isNull(ticketCategorySeatMap) || ticketCategorySeatMap.isEmpty() || Objects.isNull(sellStatus)) {
            return Convergence.NOT_CONVERGED;
        }
        boolean sold = Objects.equals(sellStatus, SellStatus.SOLD.getCode());
        OrderStatus operationStatus = resolveOperationStatus(payload);
        boolean refund = Objects.equals(operationStatus, OrderStatus.REFUND);
        boolean missingCacheObserved = false;
        try {
            for (Map.Entry<Long, List<Long>> entry : ticketCategorySeatMap.entrySet()) {
                Long ticketCategoryId = entry.getKey();
                List<Long> seatIdList = entry.getValue();
                if (Objects.isNull(ticketCategoryId) || CollectionUtil.isEmpty(seatIdList)) {
                    return Convergence.NOT_CONVERGED;
                }
                List<String> seatIdKeys = seatIdList.stream().map(String::valueOf).toList();
                Map<String, String> denseMap = redisCache.multiGetForHashWithNulls(
                        RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_DENSE_INDEX,
                                payload.getProgramId(), ticketCategoryId), seatIdKeys, String.class);
                if (denseMap == null || denseMap.isEmpty()) {
                    missingCacheObserved = true;
                    continue;
                }
                List<String> denseKeys = denseMap.values().stream().distinct().toList();
                Map<String, String> ownersCat = redisCache.multiGetForHashWithNulls(
                        RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_LOCK_OWNER_CATEGORY,
                                payload.getProgramId(), ticketCategoryId), denseKeys, String.class);
                byte[] avail = redisCache.getBytes(RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_AVAIL_BITMAP, payload.getProgramId(), ticketCategoryId));
                byte[] soldBm = redisCache.getBytes(RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_SOLD_BITMAP, payload.getProgramId(), ticketCategoryId));
                if (avail == null || soldBm == null) {
                    missingCacheObserved = true;
                    continue;
                }
                for (String seatId : seatIdKeys) {
                    String denseStr = denseMap.get(seatId);
                    if (denseStr == null) {
                        missingCacheObserved = true;
                        continue;
                    }
                    int denseIdx = Integer.parseInt(denseStr);
                    String owner = ownersCat.get(denseStr);
                    if (Objects.equals(owner, String.valueOf(payload.getOrderNumber()))) {
                        // 反向 Lua 还没执行（owner 仍归本单），DB 不能先走。
                        return Convergence.NOT_CONVERGED;
                    }
                    boolean availBit = getBit(avail, denseIdx);
                    boolean soldBit = getBit(soldBm, denseIdx);
                    if (sold) {
                        if (!soldBit || availBit) {
                            return Convergence.NOT_CONVERGED;
                        }
                    } else if (refund) {
                        if (!availBit || soldBit) {
                            return Convergence.NOT_CONVERGED;
                        }
                    } else {
                        if (availBit && !soldBit) {
                            continue;
                        }
                        if (soldBit || (owner != null && !Objects.equals(owner, String.valueOf(payload.getOrderNumber())))) {
                            return Convergence.OCCUPIED_ELSEWHERE;
                        }
                        return Convergence.NOT_CONVERGED;
                    }
                }
            }
            if (missingCacheObserved) {
                log.warn("Redis 座位位图缓存缺失，允许节目 DB 先收敛 orderNumber : {} programId : {}",
                        payload.getOrderNumber(), payload.getProgramId());
            }
        } catch (Exception e) {
            // Redis 不可用属于"不知道"，按未收敛处理（宁可晚一点推 DB，也不能推早了）
            log.warn("校验 Redis 收敛状态失败，按未收敛处理 orderNumber : {}", payload.getOrderNumber(), e);
            return Convergence.NOT_CONVERGED;
        }
        return Convergence.CONVERGED;
    }

    private boolean getBit(byte[] bitmap, int offset) {
        int byteIndex = offset >>> 3;
        if (byteIndex >= bitmap.length) {
            return false;
        }
        return (bitmap[byteIndex] & (1 << (7 - (offset & 7)))) != 0;
    }

    /**
     * Redis 反向同步的重试入口。
     * <p>
     * 新 Lua 已经按 orderNumber 做归属校验并具备幂等性，重放不会重复回补余票。
     * 因此这里可以在 outbox 重试时主动补跑一次反向同步，而不是只能依赖 afterCommit 那一次。
     */
    private Convergence ensureRedisConverged(ProgramSyncPayload payload) {
        Convergence current = redisConverged(payload);
        if (current != Convergence.NOT_CONVERGED) {
            return current;
        }
        try {
            OrderStatus operationStatus = resolveOperationStatus(payload);
            orderProgramCacheReverseService.syncProgramCache(
                    payload.getProgramId(),
                    payload.getOrderNumber(),
                    payload.getTicketCategorySeatMap(),
                    operationStatus,
                    payload.getIdentifierId(),
                    payload.getUserId(),
                    java.util.Collections.emptyList());
            return redisConverged(payload);
        } catch (Exception e) {
            log.warn("Redis 反向同步重试失败 orderNumber : {}", payload.getOrderNumber(), e);
            return Convergence.NOT_CONVERGED;
        }
    }

    /**
     * 解析这次同步对应的订单操作。旧 payload 只有 sellStatus：
     * SOLD → PAY，NO_SOLD → CANCEL，保持向后兼容。
     */
    private OrderStatus resolveOperationStatus(ProgramSyncPayload payload) {
        if (Objects.nonNull(payload.getOrderStatus())) {
            OrderStatus operationStatus = OrderStatus.getRc(payload.getOrderStatus());
            if (Objects.nonNull(operationStatus)) {
                return operationStatus;
            }
        }
        if (Objects.equals(payload.getSellStatus(), SellStatus.SOLD.getCode())) {
            return OrderStatus.PAY;
        }
        // 旧 payload 没有 orderStatus。NO_SOLD 既可能是未支付取消，也可能是已支付退款；
        // 直接按 CANCEL 会把历史退款 outbox 永久卡死。用订单当前状态消歧：
        // REFUNDING/REFUND → 退款，其余 → 取消。
        if (Objects.nonNull(payload.getOrderNumber())) {
            try {
                Order order = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class)
                        .eq(Order::getOrderNumber, payload.getOrderNumber()));
                if (Objects.nonNull(order) && Objects.nonNull(order.getOrderStatus())) {
                    OrderStatus orderStatus = OrderStatus.getRc(order.getOrderStatus());
                    if (Objects.equals(orderStatus, OrderStatus.REFUND)
                            || Objects.equals(orderStatus, OrderStatus.REFUNDING)) {
                        return OrderStatus.REFUND;
                    }
                }
            } catch (Exception e) {
                log.warn("旧 outbox payload 无法查询订单状态，按取消处理 orderNumber : {}",
                        payload.getOrderNumber(), e);
            }
        }
        return OrderStatus.CANCEL;
    }

    /**
     * 推送节目数据。
     *
     * @return true=节目服务返回成功；false=业务失败或调用异常（调用方再复核）
     */
    private boolean pushProgramData(ProgramSyncPayload payload) {
        ProgramOperateDataDto programOperateDataDto = buildProgramOperateDataDto(payload);
        try {
            ApiResponse<Boolean> response = programClient.operateProgramData(programOperateDataDto);
            if (Objects.nonNull(response)
                    && Objects.equals(response.getCode(), BaseCode.SUCCESS.getCode())) {
                return true;
            }
            log.warn("program服务 operateProgramData 未返回成功 orderNumber : {} response : {}",
                    payload.getOrderNumber(), JSON.toJSONString(response));
            return false;
        } catch (Exception e) {
            // 超时/连接失败：可能已经改成功了，交给 programApplied 复核
            log.warn("program服务 operateProgramData 调用异常 orderNumber : {} dto : {}",
                    payload.getOrderNumber(), JSON.toJSONString(programOperateDataDto), e);
            return false;
        }
    }

    /**
     * 复核：节目服务 DB 里的座位是否已经全部等于目标状态。
     * 用于区分"推送成功但响应丢了"和"真的没生效"。
     */
    private boolean programApplied(ProgramSyncPayload payload) {
        List<Long> seatIdList = payload.getAllSeatIdList();
        Integer sellStatus = payload.getSellStatus();
        if (CollectionUtil.isEmpty(seatIdList) || Objects.isNull(sellStatus)) {
            return false;
        }
        try {
            SeatSellStatusDto seatSellStatusDto = new SeatSellStatusDto();
            seatSellStatusDto.setProgramId(payload.getProgramId());
            seatSellStatusDto.setSeatIdList(seatIdList);
            ApiResponse<List<SeatSellStatusVo>> response = programClient.selectSeatSellStatus(seatSellStatusDto);
            if (Objects.isNull(response) || !Objects.equals(response.getCode(), BaseCode.SUCCESS.getCode())) {
                return false;
            }
            List<SeatSellStatusVo> seatSellStatusVoList = response.getData();
            // 座位必须一个不少地查回来：缺任何一个都说明没收敛
            if (CollectionUtil.isEmpty(seatSellStatusVoList) || seatSellStatusVoList.size() != seatIdList.size()) {
                return false;
            }
            for (SeatSellStatusVo seatSellStatusVo : seatSellStatusVoList) {
                if (!Objects.equals(seatSellStatusVo.getSellStatus(), sellStatus)) {
                    return false;
                }
            }
            return true;
        } catch (Exception e) {
            log.warn("复核节目服务座位状态失败 orderNumber : {}", payload.getOrderNumber(), e);
            return false;
        }
    }

    /**
     * 把 payload 转成节目服务的入参（与支付/取消链路里的 DTO 完全一致）。
     */
    public static ProgramOperateDataDto buildProgramOperateDataDto(ProgramSyncPayload payload) {
        ProgramOperateDataDto programOperateDataDto = new ProgramOperateDataDto();
        programOperateDataDto.setProgramId(payload.getProgramId());
        // 节目服务侧用真实 orderNumber 校验锁座归属；identifierId 只用于 Redis 对账流水键。
        programOperateDataDto.setOrderNumber(payload.getOrderNumber());
        programOperateDataDto.setSeatIdList(payload.getAllSeatIdList());
        programOperateDataDto.setTicketCategoryCountDtoList(payload.getTicketCategoryCountDtoList());
        programOperateDataDto.setSellStatus(payload.getSellStatus());
        programOperateDataDto.setOrderVersion(payload.getOrderVersion());
        programOperateDataDto.setOperateStatus(payload.getOrderStatus());
        return programOperateDataDto;
    }

    private void markDone(Long orderNumber) {
        try {
            orderProgramSyncMapper.markDone(orderNumber);
        } catch (Exception e) {
            // 标记失败会让这条被重复推进：节目服务对重复推送是幂等的，可以接受
            log.error("标记节目数据已同步失败（下轮可能重复推进，节目服务侧幂等）orderNumber : {}", orderNumber, e);
        }
    }

    /**
     * 排下一轮重试；已到上限则转死信。
     *
     * @param attemptedTimes 累计已尝试次数（含本次）
     */
    private void retryOrDead(Long orderNumber, int attemptedTimes, String reason) {
        String error = truncate(reason);
        if (attemptedTimes >= MAX_ATTEMPTS) {
            try {
                orderProgramSyncMapper.markDead(orderNumber, attemptedTimes, error);
            } catch (Exception e) {
                log.error("标记节目数据同步死信失败 orderNumber : {}", orderNumber, e);
            }
            record(Metrics.RESULT_DEAD);
            log.error("节目数据同步达到最大重试次数，转人工处理 orderNumber : {} attempts : {} reason : {}",
                    orderNumber, attemptedTimes, error);
            return;
        }
        Date nextTime = DateUtils.addSecond(DateUtils.now(), (int) backoffSeconds(attemptedTimes));
        try {
            orderProgramSyncMapper.markRetry(orderNumber, attemptedTimes, nextTime, error);
        } catch (Exception e) {
            log.error("登记节目数据同步重试失败 orderNumber : {}", orderNumber, e);
        }
        log.warn("节目数据同步未完成，已排下一轮 orderNumber : {} attempts : {} nextTime : {} reason : {}",
                orderNumber, attemptedTimes, DateUtils.formatDateTime(nextTime), error);
    }

    /**
     * 指数退避：30s * 2^(n-1)，封顶 10 分钟。
     */
    private long backoffSeconds(int attemptedTimes) {
        int exponent = Math.max(attemptedTimes - 1, 0);
        // 防止移位溢出：超过 5 次后一律取封顶值
        long backoff = exponent >= 5 ? MAX_BACKOFF_SECONDS
                : Math.min(BASE_BACKOFF_SECONDS << exponent, MAX_BACKOFF_SECONDS);
        return Math.max(backoff, BASE_BACKOFF_SECONDS);
    }

    private ProgramSyncPayload parsePayload(String payloadJson) {
        if (payloadJson == null || payloadJson.isEmpty()) {
            return null;
        }
        try {
            return JSON.parseObject(payloadJson, ProgramSyncPayload.class);
        } catch (Exception e) {
            log.warn("解析节目数据同步 payload 失败", e);
            return null;
        }
    }

    private String truncate(String error) {
        if (Objects.isNull(error)) {
            return null;
        }
        return error.length() <= ERROR_MAX_LENGTH ? error : error.substring(0, ERROR_MAX_LENGTH);
    }

    private void record(String result) {
        BusinessMetrics.increment(meterRegistry, Metrics.ORDER_PROGRAM_SYNC_TOTAL, Metrics.RESULT, result);
    }

    private record ProjectionResendTask(Long orderNumber, int attemptedTimes,
                                        ProgramInventoryProjectionEvent event) {
    }
}
