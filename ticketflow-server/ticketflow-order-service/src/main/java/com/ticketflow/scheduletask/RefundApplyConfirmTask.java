package com.ticketflow.scheduletask;

import com.ticketflow.entity.OrderRefundApply;
import com.ticketflow.service.OrderRefundApplyService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 退票在途确认任务（T3-1）。
 * <p>
 * 审核通过只代表"已向渠道发起退款"，钱是否到账要看渠道结果。
 * 这里逐笔确认：确认到账 → 订单置已退单；渠道明确失败 → 回退已支付并允许重新申请；
 * 查询未知 → 保持退款中，下一轮继续。单笔异常不影响其他申请。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RefundApplyConfirmTask {

    private final OrderRefundApplyService orderRefundApplyService;

    @Value("${ticketflow.refund-apply.confirm-batch-size:50}")
    private int batchSize;

    @Scheduled(cron = "50 0/2 * * * ?")
    public void confirmRefunding() {
        List<OrderRefundApply> applyList = orderRefundApplyService.listRefunding(batchSize);
        if (applyList.isEmpty()) {
            return;
        }
        for (OrderRefundApply apply : applyList) {
            try {
                orderRefundApplyService.confirm(apply.getApplyNo());
            } catch (Exception e) {
                // 单笔异常保留退款中，下轮重试
                log.error("退票确认异常 applyNo : {}", apply.getApplyNo(), e);
            }
        }
    }
}
