package com.ticketflow.order.schedule;

import com.ticketflow.core.DistributedLockConstants;
import com.ticketflow.order.entity.OrderRefundApply;
import com.ticketflow.redisson.servicelock.LockType;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.order.service.refund.OrderRefundApplyService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 退票在途确认任务。
 * <p>
 * 审核通过只代表"已向渠道发起退款"，钱是否到账要看渠道结果。
 * 这里逐笔确认：确认到账 → 订单置已退单；渠道明确失败 → 回退已支付并允许重新申请；
 * 查询未知 → 保持退款中，下一轮继续。单笔异常不影响其他申请。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RefundApplyConfirmTask {

    private static final String[] LOCK_KEYS = {"all"};

    private final OrderRefundApplyService orderRefundApplyService;
    private final ServiceLockTool serviceLockTool;

    @Value("${ticketflow.refund-apply.confirm-batch-size:50}")
    private int batchSize;

    @Scheduled(cron = "50 0/2 * * * ?")
    public void confirmRefunding() {
        RLock lock = serviceLockTool.getLock(LockType.Reentrant,
                DistributedLockConstants.REFUND_APPLY_CONFIRM_LOCK, LOCK_KEYS);
        if (!serviceLockTool.tryLock(lock, "REFUND_APPLY_CONFIRM")) {
            return;
        }
        try {
            List<OrderRefundApply> applyList = orderRefundApplyService.listRefunding(batchSize);
            if (applyList.isEmpty()) {
                return;
            }
            for (OrderRefundApply apply : applyList) {
                try {
                    // 带上 order_number（分片键）：确认是每 2 分钟一轮的批量入口，
                    // 只按 apply_no 查会广播到 16 张物理表。
                    orderRefundApplyService.confirm(apply.getOrderNumber(), apply.getApplyNo());
                } catch (Exception e) {
                    // 单笔异常保留退款中，下轮重试；但必须推进退避时间。
                    // 不推进的话这条会被下一轮立刻重新取到，持续占住本批名额之一——
                    // 若它是"数据本身有问题"导致的永久失败，就等于长期挤占后面能推进的申请。
                    log.error("退票确认异常，已退避到下轮 applyNo : {}", apply.getApplyNo(), e);
                    orderRefundApplyService.markConfirmAttemptFailed(
                            apply.getOrderNumber(), apply.getApplyNo());
                }
            }
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }
}
