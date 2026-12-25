package com.ticketflow.order.schedule;

import com.ticketflow.observability.Metrics;
import com.ticketflow.redisson.servicelock.LockType;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.order.service.order.OrderProgramSyncService;
import com.ticketflow.scheduling.ScheduledRoundRunner;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import static com.ticketflow.core.DistributedLockConstants.ORDER_PROGRAM_SYNC_TASK_LOCK;

/**
 * 节目数据同步任务：把 outbox 表（{@code d_order_program_sync}）里没推成功的节目数据推到目标状态。
 * <p>
 * <b>为什么需要一个任务</b>：支付/取消时 Redis 由 Lua 原子收敛，但节目服务的 DB 是派生态，
 * 靠事务外一次 Feign 调用推进。那次调用会失败（超时、节目服务重启、网络抖动），
 * 而失败只会留下一行日志——Redis 与 DB 从此永久分叉，座位在 Redis 里已售出、在 DB 里还是锁定，
 * 后台报表、选座校验全部读到脏数据，且没有任何东西会再去修正它。
 * 这类"必须完成"的推送与状态 CAS 在同一个本地事务里登记进 outbox 表（{@code d_order_program_sync}），
 * 失败由这里重试到成功或转死信。
 * <p>
 * <b>两条不可违反的规则</b>：
 * <ul>
 *   <li><b>不重放 Lua</b>：Lua 的取消分支是无条件归还余量，重放会双倍还票。这里只重推 Feign，绝不重放脚本。</li>
 *   <li><b>Redis 不收敛就不推 DB</b>：Redis 是权威源。这道判断在 {@link OrderProgramSyncService} 内完成，
 *       未收敛的记录只会退避，不会让 DB 跑到 Redis 前面。</li>
 * </ul>
 * <p>
 * 两个轮次（同步 / 差异扫描）各自一个 {@link ScheduledRoundRunner}：分开是为了避免"扫描把同步挤掉"，
 * 它们用同一把锁的不同 key（{@code all} / {@code unsynced_scan}），互不阻塞。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderProgramSyncTask {

    /**
     * 同步轮次的互斥 key（多实例只让一个跑）。
     */
    private static final String[] SYNC_LOCK_KEYS = {"all"};

    /**
     * 差异扫描的互斥 key：和同步轮次用不同的 key，避免互相把对方锁掉。
     */
    private static final String[] SCAN_LOCK_KEYS = {"unsynced_scan"};

    private final OrderProgramSyncService orderProgramSyncService;
    private final MeterRegistry meterRegistry;
    private final ServiceLockTool serviceLockTool;
    /**
     * 同步轮次的执行器：单线程 + 不排队。上一轮没跑完就跳过本轮（记 skipped）。
     */
    private final ScheduledRoundRunner syncRunner = ScheduledRoundRunner.create(
            "order-program-sync-task", Metrics.ORDER_PROGRAM_SYNC_TOTAL, this::metricRegistry);

    /**
     * 差异扫描的执行器：与同步轮次分开，避免"扫描把同步挤掉"。
     */
    private final ScheduledRoundRunner scanRunner = ScheduledRoundRunner.create(
            "order-program-unsynced-scan-task", Metrics.ORDER_PROGRAM_SYNC_TOTAL, this::metricRegistry);

    @PreDestroy
    public void shutdown() {
        syncRunner.shutdown();
        scanRunner.shutdown();
    }

    /**
     * 每分钟推进一批到期的待同步记录。
     * <p>
     * 频次选 1 分钟而不是更短：首次推送已经在 afterCommit 里做过一次，
     * 这里处理的是"那一次没成功"的少量残留，1 分钟的量级对用户体验（后台报表/选座校验）足够。
     */
    @Scheduled(cron = "40 0/1 * * * ? ")
    public void syncProgramData() {
        syncRunner.submit(
                () -> serviceLockTool.getLock(LockType.Reentrant, ORDER_PROGRAM_SYNC_TASK_LOCK, SYNC_LOCK_KEYS),
                "其它实例正在执行节目数据同步，本轮跳过",
                () -> {
                    int settled = orderProgramSyncService.syncDueOrders();
                    if (settled > 0) {
                        log.info("节目数据同步本轮收敛 {} 笔", settled);
                    }
                });
    }

    /**
     * 每 5 分钟做一次差异扫描：找"已经终态却没有登记同步"的 V2 订单。
     * <p>
     * 正常情况下这样的行不存在（入队和状态 CAS 同事务）。真出现就说明有写路径绕过了 outbox，
     * 而这些行没有 payload、无法自动重放——只上报指标和日志，交人工按订单核对节目服务 DB。
     * 扫描是只读的，但也要互斥：否则多实例会重复上报同一批订单，让告警失去意义。
     */
    @Scheduled(cron = "45 0/5 * * * ? ")
    public void scanUnsyncedTerminalOrders() {
        scanRunner.submit(
                () -> serviceLockTool.getLock(LockType.Reentrant, ORDER_PROGRAM_SYNC_TASK_LOCK, SCAN_LOCK_KEYS),
                "其它实例正在执行节目数据同步差异扫描，本轮跳过",
                orderProgramSyncService::scanTerminalWithoutSync);
    }

    /**
     * 只供 {@code this::metricRegistry} 用：字段初始化表达式里不能直接读 blank final 字段，
     * 方法引用把取值推迟到执行期，见 {@link ScheduledRoundRunner} 的延迟建池说明。
     */
    private MeterRegistry metricRegistry() {
        return meterRegistry;
    }
}