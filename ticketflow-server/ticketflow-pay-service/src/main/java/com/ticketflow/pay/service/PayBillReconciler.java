package com.ticketflow.pay.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.pay.entity.PayBill;
import com.ticketflow.enums.PayBillStatus;
import com.ticketflow.pay.mapper.PayBillMapper;
import com.ticketflow.util.DateUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Date;
import java.util.Objects;

/**
 * 支付账单状态收敛：渠道结果 → 本地账单的 CAS 更新。
 * <p>
 * 主动查单任务与用户主动查询共用同一套“只从读到的状态流转、已支付补 payTime”的规则，
 * 避免两处条件更新逻辑漂移造成资损。
 */
@Component
@RequiredArgsConstructor
public class PayBillReconciler {

    private final PayBillMapper payBillMapper;

    /**
     * 仅当本地账单仍处于 expectedStatus 时才更新为 targetStatus。
     *
     * @param outOrderNo      商户订单号
     * @param expectedStatus  更新前的期望状态（CAS 条件）
     * @param targetStatus    渠道返回的目标状态
     * @param existingPayTime 本地已有支付时间；为空且目标为已支付时补当前时间
     * @param tradeNumber     渠道交易凭证号；非空时落库，供对账与赔付查询
     * @return true 表示本次真正更新了账单
     */
    public boolean updateStatusIfMatch(String outOrderNo, Integer expectedStatus,
                                       Integer targetStatus, Date existingPayTime, String tradeNumber) {
        PayBill updatePayBill = new PayBill();
        updatePayBill.setPayBillStatus(targetStatus);
        if (tradeNumber != null && !tradeNumber.isBlank()) {
            updatePayBill.setTradeNumber(tradeNumber);
        }
        if (Objects.equals(targetStatus, PayBillStatus.PAY.getCode()) && Objects.isNull(existingPayTime)) {
            updatePayBill.setPayTime(DateUtils.now());
        } else if (Objects.equals(targetStatus, PayBillStatus.CANCEL.getCode())) {
            updatePayBill.setCloseTime(DateUtils.now());
        }
        int updated = payBillMapper.update(updatePayBill, Wrappers.lambdaUpdate(PayBill.class)
                .eq(PayBill::getOutOrderNo, outOrderNo)
                .eq(PayBill::getPayBillStatus, expectedStatus));
        return updated > 0;
    }
}
