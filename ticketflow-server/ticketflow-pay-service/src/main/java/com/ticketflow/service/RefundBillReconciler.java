package com.ticketflow.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.entity.PayBill;
import com.ticketflow.entity.RefundBill;
import com.ticketflow.enums.PayBillStatus;
import com.ticketflow.enums.RefundStatus;
import com.ticketflow.mapper.PayBillMapper;
import com.ticketflow.mapper.RefundBillMapper;
import com.ticketflow.util.DateUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * 退款结果收敛：回填退款单状态，并在“已确认到账”累计达到支付金额时把账单置为已退款。
 * <p>
 * 主动退款确认任务与退款接口返回共用同一套口径，避免两处累计/条件更新逻辑漂移。
 */
@Component
@RequiredArgsConstructor
public class RefundBillReconciler {

    private final RefundBillMapper refundBillMapper;
    private final PayBillMapper payBillMapper;

    /**
     * 回填渠道退款结果。
     * <p>
     * 账单置 REFUND 只统计 refund_status=2 的单：在途（0/1）单最终可能失败，
     * 若按含在途的累计判断，在途单失败后账单已置 REFUND 无法继续退款，会导致少退。
     */
    /**
     * 回填渠道退款结果（CAS）。
     * <p>
     * 必须带期望状态：退款确认任务与 {@code PayService.refund} 是两个写入方且不共享锁，
     * 无条件的 {@code updateById} 会让"确认到账"（2）被并发的"重新驱动/失败回置"（0/1）
     * 覆盖掉，本地就永远拿不到退款终态。
     *
     * @return true = 本次真正推进了退款单状态；false = 状态已被并发改动或已是目标状态
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean applyResult(RefundBill refundBill, Integer refundStatus, PayBill payBill) {
        RefundBill updateRefundBill = new RefundBill();
        updateRefundBill.setRefundStatus(refundStatus);
        // 只有真正退款成功才写退款时间：它对外是"钱到账时间"，不是"最后一次查询时间"
        updateRefundBill.setRefundTime(Objects.equals(refundStatus, RefundStatus.REFUND_SUCCESS.getCode())
                ? DateUtils.now() : null);
        int rows = refundBillMapper.update(updateRefundBill, Wrappers.lambdaUpdate(RefundBill.class)
                .eq(RefundBill::getId, refundBill.getId())
                .eq(RefundBill::getOutOrderNo, refundBill.getOutOrderNo())
                .eq(RefundBill::getRefundStatus, refundBill.getRefundStatus()));
        if (rows <= 0) {
            return false;
        }
        if (!Objects.equals(refundStatus, RefundStatus.REFUND_SUCCESS.getCode())) {
            // 非成功结果：受理待确认(0)/处理中(1) 说明钱在途，把账单推进到 REFUNDING；
            // 失败(3) 说明渠道明确没退成，账单应回到 PAY 让用户能重新申请。
            // 非成功结果也必须同步账单状态，否则「在途」和「已收妥」在账单上无法区分。
            syncPayBillStatusForRefundInFlight(refundStatus, payBill);
            return true;
        }
        BigDecimal confirmedRefundedAmount = refundBillMapper.selectList(
                        Wrappers.lambdaQuery(RefundBill.class)
                                .eq(RefundBill::getOutOrderNo, payBill.getOutOrderNo())
                                .eq(RefundBill::getStatus, 1)
                                .eq(RefundBill::getRefundStatus, RefundStatus.REFUND_SUCCESS.getCode()))
                .stream()
                .filter(bill -> Objects.equals(bill.getRefundStatus(), RefundStatus.REFUND_SUCCESS.getCode()))
                .map(RefundBill::getRefundAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (confirmedRefundedAmount.compareTo(payBill.getPayAmount()) < 0) {
            // 还没退满：账单保持已支付，允许后续继续退
            return true;
        }
        PayBill updatePayBill = new PayBill();
        updatePayBill.setPayBillStatus(PayBillStatus.REFUND.getCode());
        // 条件更新兜底并发：支持从 PAY 或 REFUNDING（异步退款在途态）推进到 REFUND；0 行说明已被其他流程更新
        payBillMapper.update(updatePayBill, Wrappers.lambdaUpdate(PayBill.class)
                .eq(PayBill::getOutOrderNo, payBill.getOutOrderNo())
                .in(PayBill::getPayBillStatus,
                        PayBillStatus.PAY.getCode(), PayBillStatus.REFUNDING.getCode()));
        return true;
    }
    /**
     * 退款在途/失败时同步账单状态。
     * <p>
     * <ul>
     *   <li>受理待确认(0)、处理中(1) → {@link PayBillStatus#REFUNDING}：钱在途，挡住重复退款与渠道回写；</li>
     *   <li>失败(3) → 回退 {@link PayBillStatus#PAY}：渠道明确没退成，账单必须恢复「已收款」，
     *       否则用户看到的是「退款中」而其实一分钱没退，重新申请也进不来。</li>
     * </ul>
     * 都用 CAS（期望当前值是 PAY 或 REFUNDING），避免把并发推进到 REFUND 的账单拉回来。
     */
    private void syncPayBillStatusForRefundInFlight(Integer refundStatus, PayBill payBill) {
        Integer targetStatus = Objects.equals(refundStatus, RefundStatus.REFUND_FAIL.getCode())
                ? PayBillStatus.PAY.getCode() : PayBillStatus.REFUNDING.getCode();
        PayBill updatePayBill = new PayBill();
        updatePayBill.setPayBillStatus(targetStatus);
        payBillMapper.update(updatePayBill, Wrappers.lambdaUpdate(PayBill.class)
                .eq(PayBill::getOutOrderNo, payBill.getOutOrderNo())
                .in(PayBill::getPayBillStatus,
                        PayBillStatus.PAY.getCode(), PayBillStatus.REFUNDING.getCode()));
    }
}