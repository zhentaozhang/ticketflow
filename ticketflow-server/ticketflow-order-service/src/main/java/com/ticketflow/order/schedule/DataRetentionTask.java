package com.ticketflow.order.schedule;

import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.order.entity.Order;
import com.ticketflow.order.entity.OrderProgram;
import com.ticketflow.order.entity.OrderTicketUserRecord;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.order.service.enums.ReconciliationStatus;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.order.mapper.OrderProgramMapper;
import com.ticketflow.order.mapper.OrderProgramSyncMapper;
import com.ticketflow.order.mapper.OrderTicketUserMapper;
import com.ticketflow.order.mapper.OrderTicketUserRecordMapper;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.redisson.servicelock.LockType;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.order.service.enums.HandleStatus;
import com.ticketflow.util.DateUtils;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

import static com.ticketflow.core.DistributedLockConstants.DATA_RETENTION_TASK_LOCK;

/**
 * 数据生命周期治理：清理对账/流水、归档终态订单。
 * <p>
 * 默认<b>关闭</b>且默认 dry-run：只统计不执行；确认量级与筛选口径后再显式开启真实执行。
 * 只处理已经进入终态、且对账完成的数据；未对账、有问题、在途订单一律不动。
 * <p>
 * 清理口径：
 * <ul>
 *   <li>d_order_program：handle_status=2 且创建超过 {@code reconcile-days}（默认 7 天）；</li>
 *   <li>d_order_ticket_user_record：reconciliation_status ∈ (2,3) 且创建超过 {@code flow-days}（默认 30 天）；</li>
 *   <li>d_order：已取消/已退单、主表与支付对账均已完成、创建超过 {@code order-days}（默认 365 天）；
 *       先写冷归档文件（NDJSON）成功后才删除，写失败整批不删。</li>
 * </ul>
 * <b>重要语义</b>：全局配置了 {@code mybatis-plus.global-config.db-config.logic-delete-field=status}，
 * 因此这里所有 {@code delete}/{@code deleteBatchIds} 实际执行的是 {@code UPDATE ... SET status = 0}，
 * 行仍在表里、磁盘与索引都不会收缩。它带来的是"业务不可见"，不是"物理清理"。
 * <p>
 * 若确实需要释放磁盘，必须显式走物理删除（原生 {@code DELETE}），并先确认归档文件可恢复；
 * 该动作不可逆，不在本任务默认行为内。本任务把它如实上报为
 * {@link Metrics#RESULT_LOGICAL_ONLY} 桶，避免"跑了治理任务表却还在长"这种认知偏差。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DataRetentionTask {

    private final OrderMapper orderMapper;
    private final OrderTicketUserMapper orderTicketUserMapper;
    private final OrderTicketUserRecordMapper orderTicketUserRecordMapper;
    private final OrderProgramMapper orderProgramMapper;
    private final OrderProgramSyncMapper orderProgramSyncMapper;
    private final ServiceLockTool serviceLockTool;
    private final MeterRegistry meterRegistry;
    private final TransactionTemplate transactionTemplate;

    /** 全局单锁：清理/归档跨全表，多实例不能并发执行。 */
    private static final String[] LOCK_KEYS = {"all"};

    @Value("${ticketflow.retention.enabled:false}")
    private boolean enabled;

    @Value("${ticketflow.retention.dry-run:true}")
    private boolean dryRun;

    @Value("${ticketflow.retention.reconcile-days:7}")
    private int reconcileDays;

    @Value("${ticketflow.retention.flow-days:30}")
    private int flowDays;

    @Value("${ticketflow.retention.outbox-days:30}")
    private int outboxDays;

    @Value("${ticketflow.retention.order-days:365}")
    private int orderDays;

    @Value("${ticketflow.retention.batch-size:200}")
    private int batchSize;

    @Value("${ticketflow.retention.order-archive-enabled:false}")
    private boolean orderArchiveEnabled;

    @Value("${ticketflow.retention.archive-dir:./data/archive}")
    private String archiveDir;

    /**
     * 每天 03:40 执行：避开对账、支付确认与关单任务的高峰时段。
     */
    @Scheduled(cron = "15 40 3 * * ?")
    public void run() {
        if (!enabled) {
            return;
        }
        RLock lock = serviceLockTool.getLock(LockType.Reentrant, DATA_RETENTION_TASK_LOCK, LOCK_KEYS);
        if (!serviceLockTool.tryLock(lock, "DATA_RETENTION_TASK")) {
            return;
        }
        try {
            purgeOrderProgram();
            purgeTicketUserRecord();
            purgeSyncedOutbox();
            archiveTerminalOrders();
        } catch (Exception e) {
            log.error("数据治理任务异常", e);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    private void purgeOrderProgram() {
        int rows = Math.toIntExact(orderProgramMapper.selectCount(
                Wrappers.lambdaQuery(OrderProgram.class)
                        .eq(OrderProgram::getHandleStatus, HandleStatus.YES_HANDLE.getCode())
                        .lt(OrderProgram::getCreateTime, DateUtils.addDay(DateUtils.now(), -reconcileDays))));
        log.info("数据治理[d_order_program] 待清理 {} 行 dryRun : {}", rows, dryRun);
        BusinessMetrics.increment(meterRegistry, Metrics.DATA_RETENTION_TOTAL,
                Metrics.RESULT, dryRun ? Metrics.RESULT_DRY_RUN : Metrics.RESULT_SUCCESS);
        if (dryRun || rows == 0) {
            return;
        }
        int deleted = 0;
        while (true) {
            List<OrderProgram> batch = orderProgramMapper.selectList(
                    Wrappers.lambdaQuery(OrderProgram.class)
                            .eq(OrderProgram::getHandleStatus, HandleStatus.YES_HANDLE.getCode())
                            .lt(OrderProgram::getCreateTime, DateUtils.addDay(DateUtils.now(), -reconcileDays))
                            .last("limit " + Math.max(1, batchSize)));
            if (batch.isEmpty()) {
                break;
            }
            orderProgramMapper.deleteBatchIds(batch.stream().map(OrderProgram::getId).toList());
            deleted += batch.size();
            if (batch.size() < Math.max(1, batchSize)) {
                break;
            }
        }
        log.info("数据治理[d_order_program] 已逻辑删除（status=0，行仍在表内）{} 行", deleted);
        BusinessMetrics.increment(meterRegistry, Metrics.DATA_RETENTION_TOTAL,
                Metrics.RESULT, Metrics.RESULT_LOGICAL_ONLY);
    }

    private void purgeTicketUserRecord() {
        int rows = Math.toIntExact(orderTicketUserRecordMapper.selectCount(
                Wrappers.lambdaQuery(OrderTicketUserRecord.class)
                        .in(OrderTicketUserRecord::getReconciliationStatus,
                                ReconciliationStatus.RECONCILIATION_SUCCESS.getCode(),
                                ReconciliationStatus.RECONCILIATION_FINISH.getCode())
                        .lt(OrderTicketUserRecord::getCreateTime, DateUtils.addDay(DateUtils.now(), -flowDays))));
        log.info("数据治理[d_order_ticket_user_record] 待清理 {} 行 dryRun : {}", rows, dryRun);
        BusinessMetrics.increment(meterRegistry, Metrics.DATA_RETENTION_TOTAL,
                Metrics.RESULT, dryRun ? Metrics.RESULT_DRY_RUN : Metrics.RESULT_SUCCESS);
        if (dryRun || rows == 0) {
            return;
        }
        int deleted = 0;
        while (true) {
            List<OrderTicketUserRecord> batch = orderTicketUserRecordMapper.selectList(
                    Wrappers.lambdaQuery(OrderTicketUserRecord.class)
                            .in(OrderTicketUserRecord::getReconciliationStatus,
                                    ReconciliationStatus.RECONCILIATION_SUCCESS.getCode(),
                                    ReconciliationStatus.RECONCILIATION_FINISH.getCode())
                            .lt(OrderTicketUserRecord::getCreateTime, DateUtils.addDay(DateUtils.now(), -flowDays))
                            .last("limit " + Math.max(1, batchSize)));
            if (batch.isEmpty()) {
                break;
            }
            orderTicketUserRecordMapper.deleteBatchIds(batch.stream().map(OrderTicketUserRecord::getId).toList());
            deleted += batch.size();
            if (batch.size() < Math.max(1, batchSize)) {
                break;
            }
        }
        log.info("数据治理[d_order_ticket_user_record] 已逻辑删除（status=0，行仍在表内）{} 行", deleted);
        BusinessMetrics.increment(meterRegistry, Metrics.DATA_RETENTION_TOTAL,
                Metrics.RESULT, Metrics.RESULT_LOGICAL_ONLY);
    }

    private void archiveTerminalOrders() {
        if (!orderArchiveEnabled) {
            long rows = orderMapper.selectCount(terminalOrderQuery());
            log.info("数据治理[d_order] 归档未开启，符合归档条件的订单 {} 笔", rows);
            BusinessMetrics.increment(meterRegistry, Metrics.DATA_RETENTION_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_SKIPPED);
            return;
        }
        List<Order> batch = orderMapper.selectList(terminalOrderQuery()
                .last("limit " + Math.max(1, batchSize)));
        if (batch.isEmpty()) {
            return;
        }
        // 节目数据没收敛的订单不许归档：outbox 行还在、订单行却已不可见，那笔同步就没有归属可查。
        // 判据查 outbox 表：
        // 剔掉 sync_status in (1,3)（待同步 / 死信）的订单号。这一步必须按分片键 IN 精确路由，
        // 放在 SQL 里做关联子查询会在 ShardingSphere 改写后变得不可控。
        List<Long> candidateNumbers = batch.stream().map(Order::getOrderNumber).toList();
        List<Long> unconverged = orderProgramSyncMapper.selectUnconverged(candidateNumbers);
        if (!unconverged.isEmpty()) {
            java.util.Set<Long> unconvergedSet = new java.util.HashSet<>(unconverged);
            List<Order> converged = batch.stream()
                    .filter(order -> !unconvergedSet.contains(order.getOrderNumber()))
                    .toList();
            log.info("数据治理[d_order] 跳过 {} 笔节目数据未收敛的订单", unconverged.size());
            batch = converged;
            if (batch.isEmpty()) {
                BusinessMetrics.increment(meterRegistry, Metrics.DATA_RETENTION_TOTAL,
                        Metrics.RESULT, Metrics.RESULT_SKIPPED);
                return;
            }
        }
        if (dryRun) {
            log.info("数据治理[d_order] 待归档 {} 笔 dryRun : {}", batch.size(), dryRun);
            BusinessMetrics.increment(meterRegistry, Metrics.DATA_RETENTION_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_DRY_RUN);
            return;
        }
        try {
            archiveToFile(batch);
        } catch (IOException e) {
            // 归档写失败整批不删：宁可下一轮重试，也不能让唯一副本丢失
            log.error("数据治理[d_order] 归档文件写入失败，本批不删除", e);
            BusinessMetrics.increment(meterRegistry, Metrics.DATA_RETENTION_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_ERROR);
            return;
        }
        List<Long> orderNumbers = batch.stream().map(Order::getOrderNumber).toList();
        List<Long> orderIds = batch.stream().map(Order::getId).toList();
        transactionTemplate.executeWithoutResult(status -> {
            orderTicketUserMapper.delete(Wrappers.lambdaQuery(com.ticketflow.order.entity.OrderTicketUser.class)
                    .in(com.ticketflow.order.entity.OrderTicketUser::getOrderNumber, orderNumbers));
            orderTicketUserRecordMapper.delete(Wrappers.lambdaQuery(OrderTicketUserRecord.class)
                    .in(OrderTicketUserRecord::getOrderNumber, orderNumbers));
            orderProgramMapper.delete(Wrappers.lambdaQuery(OrderProgram.class)
                    .in(OrderProgram::getOrderNumber, orderNumbers));
            orderMapper.deleteBatchIds(orderIds);
        });
        log.info("数据治理[d_order] 已归档并逻辑删除（status=0，行仍在表内）{} 笔", batch.size());
        BusinessMetrics.increment(meterRegistry, Metrics.DATA_RETENTION_TOTAL,
                Metrics.RESULT, Metrics.RESULT_LOGICAL_ONLY);
    }

    /**
     * 已成功的 outbox 只是「推过什么」的审计线索，超过保留期后物理删除。
     * 待同步与死信必须保留，否则会丢掉唯一可重放的 payload。
     */
    private void purgeSyncedOutbox() {
        java.util.Date before = DateUtils.addDay(DateUtils.now(), -outboxDays);
        if (dryRun) {
            log.info("数据治理[d_order_program_sync] dryRun，保留最近 {} 天已同步记录", outboxDays);
            BusinessMetrics.increment(meterRegistry, Metrics.DATA_RETENTION_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_DRY_RUN);
            return;
        }
        int deleted = 0;
        int limit = Math.max(1, batchSize);
        while (true) {
            List<Long> orderNumbers = orderProgramSyncMapper.selectSyncedOrderNumbersBefore(before, limit);
            if (orderNumbers == null || orderNumbers.isEmpty()) {
                break;
            }
            int rows = orderProgramSyncMapper.deleteSyncedByOrderNumbers(orderNumbers);
            deleted += rows;
            if (orderNumbers.size() < limit || rows <= 0) {
                break;
            }
        }
        log.info("数据治理[d_order_program_sync] 已物理删除 {} 行已同步记录", deleted);
        BusinessMetrics.increment(meterRegistry, Metrics.DATA_RETENTION_TOTAL,
                Metrics.RESULT, Metrics.RESULT_SUCCESS);
    }

    private com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Order> terminalOrderQuery() {
        return Wrappers.lambdaQuery(Order.class)
                .in(Order::getOrderStatus, OrderStatus.CANCEL.getCode(), OrderStatus.REFUND.getCode())
                .in(Order::getReconciliationStatus,
                        ReconciliationStatus.RECONCILIATION_SUCCESS.getCode(),
                        ReconciliationStatus.RECONCILIATION_FINISH.getCode())
                .in(Order::getPayReconciliationStatus,
                        ReconciliationStatus.RECONCILIATION_SUCCESS.getCode(),
                        ReconciliationStatus.RECONCILIATION_FINISH.getCode())
                .lt(Order::getCreateOrderTime, DateUtils.addDay(DateUtils.now(), -orderDays));
    }

    private void archiveToFile(List<Order> orders) throws IOException {
        Path dir = Path.of(archiveDir);
        Files.createDirectories(dir);
        Path file = dir.resolve("order-archive-" + DateUtils.now().toInstant().toEpochMilli() + ".jsonl");
        StringBuilder content = new StringBuilder(orders.size() * 512);
        for (Order order : orders) {
            content.append(JSON.toJSONString(order)).append('\n');
        }
        Files.writeString(file, content, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

}
