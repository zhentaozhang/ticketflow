package com.ticketflow.pay.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ticketflow.pay.entity.PayBill;
import com.ticketflow.pay.entity.RefundBill;
import com.ticketflow.enums.PayBillStatus;
import com.ticketflow.enums.RefundStatus;
import com.ticketflow.pay.mapper.PayBillMapper;
import com.ticketflow.pay.mapper.RefundBillMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 退款账单核对测试：渠道退款成功时退款中账单迁移为已退款。
 */
@ExtendWith(MockitoExtension.class)
class RefundBillReconcilerTest {

    @Mock
    private RefundBillMapper refundBillMapper;

    @Mock
    private PayBillMapper payBillMapper;

    @InjectMocks
    private RefundBillReconciler reconciler;

    @BeforeAll
    static void initTableInfo() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, ""), PayBill.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, ""), RefundBill.class);
    }

    @Test
    void applyResult_refundingBillReceivesRefundSuccess_transitionsPayBillToRefund() {
        PayBill payBill = new PayBill();
        payBill.setId(100L);
        payBill.setOutOrderNo("20260804000000000001");
        payBill.setPayAmount(new BigDecimal("100.00"));
        payBill.setPayBillStatus(PayBillStatus.REFUNDING.getCode());

        RefundBill processingRefund = new RefundBill();
        processingRefund.setId(200L);
        processingRefund.setPayBillId(100L);
        processingRefund.setOutOrderNo("20260804000000000001");
        processingRefund.setRefundAmount(new BigDecimal("100.00"));
        processingRefund.setRefundStatus(RefundStatus.REFUND_PROCESSING.getCode());

        RefundBill confirmedRefund = new RefundBill();
        confirmedRefund.setId(200L);
        confirmedRefund.setOutOrderNo("20260804000000000001");
        confirmedRefund.setRefundAmount(new BigDecimal("100.00"));
        confirmedRefund.setRefundStatus(RefundStatus.REFUND_SUCCESS.getCode());

        when(refundBillMapper.update(any(RefundBill.class), any(LambdaUpdateWrapper.class))).thenReturn(1);
        when(refundBillMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(confirmedRefund));
        when(payBillMapper.update(any(PayBill.class), any(LambdaUpdateWrapper.class))).thenReturn(1);

        boolean applied = reconciler.applyResult(processingRefund, RefundStatus.REFUND_SUCCESS.getCode(), payBill);

        assertTrue(applied);
        ArgumentCaptor<PayBill> payBillCaptor = ArgumentCaptor.forClass(PayBill.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaUpdateWrapper<PayBill>> wrapperCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(payBillMapper).update(payBillCaptor.capture(), wrapperCaptor.capture());

        assertEquals(PayBillStatus.REFUND.getCode(), payBillCaptor.getValue().getPayBillStatus());
        LambdaUpdateWrapper<PayBill> wrapper = wrapperCaptor.getValue();
        String sqlSegment = wrapper.getSqlSegment();
        assertTrue(sqlSegment.contains("pay_bill_status"), "CAS 条件应包含 pay_bill_status: " + sqlSegment);
        Collection<Object> values = wrapper.getParamNameValuePairs().values();
        assertTrue(values.contains(PayBillStatus.PAY.getCode()),
                "CAS 期望状态应包含 PAY(13): " + values);
        assertTrue(values.contains(PayBillStatus.REFUNDING.getCode()),
                "CAS 期望状态应包含 REFUNDING(15) 以支持异步退款收敛: " + values);
    }
}
