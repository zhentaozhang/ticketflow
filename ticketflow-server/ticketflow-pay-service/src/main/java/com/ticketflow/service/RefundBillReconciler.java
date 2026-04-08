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
    @Transactional(rollbackFor = Exception.class)
    public void applyResult(RefundBill refundBill, Integer refundStatus, PayBill payBill) {
        RefundBill updateRefundBill = new RefundBill();
        updateRefundBill.setId(refundBill.getId());
        updateRefundBill.setRefundStatus(refundStatus);
        updateRefundBill.setRefundTime(DateUtils.now());
        refundBillMapper.updateById(updateRefundBill);
        if (!Objects.equals(refundStatus, RefundStatus.REFUND_SUCCESS.getCode())) {
            return;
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
            return;
        }
        PayBill updatePayBill = new PayBill();
        updatePayBill.setPayBillStatus(PayBillStatus.REFUND.getCode());
        // 条件更新兜底并发：0 行说明账单状态已被其他流程更新，不覆盖
        payBillMapper.update(updatePayBill, Wrappers.lambdaUpdate(PayBill.class)
                .eq(PayBill::getOutOrderNo, payBill.getOutOrderNo())
                .eq(PayBill::getPayBillStatus, PayBillStatus.PAY.getCode()));
    }
}