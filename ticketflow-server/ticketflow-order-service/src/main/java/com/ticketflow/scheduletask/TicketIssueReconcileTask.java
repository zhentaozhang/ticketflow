package com.ticketflow.scheduletask;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.entity.Order;
import com.ticketflow.entity.OrderTicketUser;
import com.ticketflow.mapper.OrderMapper;
import com.ticketflow.mapper.OrderTicketUserMapper;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.redisson.servicelock.LockType;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.service.TicketService;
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

    private static final String[] LOCK_KEYS = {"all"};

    private final OrderMapper orderMapper;
    private final OrderTicketUserMapper orderTicketUserMapper;
    private final TicketService ticketService;
    private final ServiceLockTool serviceLockTool;
    private final MeterRegistry meterRegistry;

    @Value("${ticketflow.ticket-issue.batch-size:50}")
    private int batchSize;

    @Value("${ticketflow.ticket-issue.enabled:true}")
    private boolean enabled;

    @Value("${ticketflow.ticket-issue.lookback-days:2}")
    private int lookbackDays;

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
            // 用"票数 < 购票人数"而不是"一张票都没有"：并发出票时部分成功（3 张出了 2 张）
            // 是常态，用 t.id IS NULL 永远补不齐，用户会少一张票且没有指标暴露。
            List<Order> orders = orderMapper.selectPaidWithMissingTickets(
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
                    List<com.ticketflow.entity.Ticket> created =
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