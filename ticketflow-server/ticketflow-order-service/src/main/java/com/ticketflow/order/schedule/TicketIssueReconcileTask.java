package com.ticketflow.order.schedule;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.order.entity.Order;
import com.ticketflow.order.entity.OrderTicketUser;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.order.entity.Ticket;
import com.ticketflow.order.mapper.OrderTicketUserMapper;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.redisson.servicelock.LockType;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.order.service.ticket.TicketService;
import com.ticketflow.util.DateUtils;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

import static com.ticketflow.core.DistributedLockConstants.TICKET_ISSUE_RECONCILE_LOCK;

/**
 * 已支付订单补票任务。
 * <p>
 * 支付成功后的出票发生在事务提交后的 afterCommit 中；如果那一次因为 DB/Redis/进程异常失败，
 * 订单已经 PAY 但没有 d_ticket 行。这里按支付时间补扫，调用同一个幂等 issueForPaidOrder。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TicketIssueReconcileTask {

    /** 全局单锁：补票扫描跨全表，多实例不并发执行。 */
    private static final String[] LOCK_KEYS = {"all"};

    private final OrderMapper orderMapper;
    private final OrderTicketUserMapper orderTicketUserMapper;
    private final com.ticketflow.order.mapper.TicketMapper ticketMapper;
    private final TicketService ticketService;
    private final ServiceLockTool serviceLockTool;
    private final MeterRegistry meterRegistry;

    @Value("${ticketflow.ticket-issue.batch-size:50}")
    private int batchSize;

    @Value("${ticketflow.ticket-issue.enabled:true}")
    private boolean enabled;

    @Value("${ticketflow.ticket-issue.lookback-days:2}")
    private int lookbackDays;

    // 每 5 分钟补扫一次，覆盖 afterCommit 出票失败后的补偿窗口
    @Scheduled(cron = "0 0/5 * * * ?")
    public void reconcile() {
        if (!enabled) {
            BusinessMetrics.increment(meterRegistry, Metrics.TICKET_OPERATE_TOTAL,
                    Metrics.RESULT, "issue_skipped");
            return;
        }
        RLock lock = serviceLockTool.getLock(LockType.Reentrant, TICKET_ISSUE_RECONCILE_LOCK, LOCK_KEYS);
        if (!serviceLockTool.tryLock(lock, "TICKET_ISSUE_RECONCILE")) {
            BusinessMetrics.increment(meterRegistry, Metrics.TICKET_OPERATE_TOTAL,
                    Metrics.RESULT, "issue_lock_skipped");
            return;
        }
        try {
            // 扫描「最近已支付的订单」，票数一致性在下面逐单比对：
            // 既覆盖"一张票都没有"，也覆盖"3 张只出了 2 张"（并发出票时是常态）。
            // 不用单条关联子查询做这件事：分片改写后行为没有 IT 覆盖，静默返回空集比漏扫更难发现。
            List<Order> orders = orderMapper.selectRecentPaidOrders(
                    DateUtils.addDay(DateUtils.now(), -Math.max(1, lookbackDays)), Math.max(1, batchSize));
            if (orders.isEmpty()) {
                BusinessMetrics.increment(meterRegistry, Metrics.TICKET_OPERATE_TOTAL,
                        Metrics.RESULT, "issue_empty");
            }
            for (Order order : orders) {
                try {
                    List<OrderTicketUser> ticketUsers = orderTicketUserMapper.selectList(
                            Wrappers.lambdaQuery(OrderTicketUser.class)
                                    .eq(OrderTicketUser::getOrderNumber, order.getOrderNumber()));
                    if (ticketUsers.isEmpty()) {
                        continue;
                    }
                    // 票数已够就跳过：否则每 5 分钟会把同一批正常订单重新走一遍出票事务
                    // （issueForPaidOrder 内部虽幂等，但每次都要查一次全量票 + 逐座位试插入）。
                    long issuedCount = ticketMapper.selectCount(
                            Wrappers.lambdaQuery(Ticket.class)
                                    .eq(Ticket::getOrderNumber, order.getOrderNumber()));
                    if (issuedCount >= ticketUsers.size()) {
                        continue;
                    }
                    log.warn("补票任务发现票数不足 orderNumber : {} tickets : {} ticketUsers : {}",
                            order.getOrderNumber(), issuedCount, ticketUsers.size());
                    List<com.ticketflow.order.entity.Ticket> created =
                            ticketService.issueForPaidOrder(order, ticketUsers);
                    if (!created.isEmpty()) {
                        BusinessMetrics.increment(meterRegistry, Metrics.TICKET_OPERATE_TOTAL,
                                Metrics.RESULT, "issue_reconciled");
                        log.info("补票任务完成 orderNumber : {} count : {}",
                                order.getOrderNumber(), created.size());
                    }
                } catch (Exception e) {
                    BusinessMetrics.increment(meterRegistry, Metrics.TICKET_OPERATE_TOTAL,
                            Metrics.RESULT, "issue_fail");
                    log.error("补票任务单笔失败，等待下一轮 orderNumber : {}", order.getOrderNumber(), e);
                }
            }
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }
}