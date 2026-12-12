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
        // 条件更新兜底并发：0 行说明账单状态已被其他流程更新，不覆盖
        payBillMapper.update(updatePayBill, Wrappers.lambdaUpdate(PayBill.class)
                .eq(PayBill::getOutOrderNo, payBill.getOutOrderNo())
                .eq(PayBill::getPayBillStatus, PayBillStatus.PAY.getCode()));
        return true;
    }
}