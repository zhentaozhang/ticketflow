package com.ticketflow.pay.schedule;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.ticketflow.pay.entity.PayBill;
import com.ticketflow.pay.entity.RefundBill;
import com.ticketflow.enums.PayBillStatus;
import com.ticketflow.enums.PayChannel;
import com.ticketflow.enums.RefundStatus;
import com.ticketflow.pay.mapper.PayBillMapper;
import com.ticketflow.pay.mapper.RefundBillMapper;
import com.ticketflow.observability.Metrics;
import com.ticketflow.pay.PayStrategyContext;
import com.ticketflow.pay.PayStrategyHandler;
import com.ticketflow.pay.service.RefundBillReconciler;
import com.ticketflow.pay.RefundResult;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.util.Date;
import java.util.List;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 退款确认任务测试：渠道确认成功且累计达标才翻转账单、处理中/失败/账单缺失跳过、超 24 小时上报 stale 告警。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RefundCheckTaskTest {

    @Mock
    private RefundBillMapper refundBillMapper;

    @Mock
    private PayBillMapper payBillMapper;

    @Mock
    private PayStrategyContext payStrategyContext;

    @Mock
    private PayStrategyHandler payStrategyHandler;

    @InjectMocks
    private RefundCheckTask refundCheckTask;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(refundCheckTask, "refundBillReconciler",
                new RefundBillReconciler(refundBillMapper, payBillMapper));
        when(payStrategyContext.get(anyString())).thenReturn(payStrategyHandler);
        // 退款单回写走 CAS：默认让条件更新命中 1 行
        when(refundBillMapper.update(any(RefundBill.class), any(LambdaUpdateWrapper.class))).thenReturn(1);
    }

    private RefundBill processingBill() {
        RefundBill bill = new RefundBill();
        bill.setId(1L);
        bill.setPayBillId(100L);
        bill.setOutOrderNo("20260804000000000001");
        bill.setOutRefundNo("1000");
        bill.setRefundAmount(new BigDecimal("100.00"));
        bill.setRefundStatus(1);
        return bill;
    }

    private PayBill payBill() {
        PayBill payBill = new PayBill();
        payBill.setId(100L);
        payBill.setOutOrderNo("20260804000000000001");
        payBill.setPayChannel(PayChannel.ALIPAY.getValue());
        payBill.setPayAmount(new BigDecimal("100.00"));
        payBill.setPayBillStatus(PayBillStatus.PAY.getCode());
        return payBill;
    }

    private RefundBill confirmedBill() {
        RefundBill bill = new RefundBill();
        bill.setId(1L);
        bill.setPayBillId(100L);
        bill.setOutOrderNo("20260804000000000001");
        bill.setOutRefundNo("1000");
        bill.setRefundAmount(new BigDecimal("100.00"));
        bill.setRefundStatus(2);
        return bill;
    }

    private RefundBill confirmed60() {
        RefundBill bill = new RefundBill();
        bill.setId(2L);
        bill.setPayBillId(100L);
        bill.setOutOrderNo("20260804000000000001");
        bill.setOutRefundNo("2000");
        bill.setRefundAmount(new BigDecimal("60.00"));
        bill.setRefundStatus(2);
        return bill;
    }

    private RefundBill processing40() {
        RefundBill bill = new RefundBill();
        bill.setId(3L);
        bill.setPayBillId(100L);
        bill.setOutOrderNo("20260804000000000001");
        bill.setOutRefundNo("3000");
        bill.setRefundAmount(new BigDecimal("40.00"));
        bill.setRefundStatus(1);
        return bill;
    }

    @Test
    void 无处理中退款单_不查渠道() {
        when(refundBillMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());

        refundCheckTask.processPendingRefunds();

        verify(payStrategyHandler, never()).queryRefund(anyString(), anyString());
    }

    @Test
    void 渠道确认成功且累计达标_翻转账单为已退款() {
        when(refundBillMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(processingBill()))
                .thenReturn(List.of(confirmedBill()));
        when(payBillMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(payBill());
        when(payStrategyHandler.queryRefund(anyString(), anyString()))
                .thenReturn(new RefundResult(true, "SUCCESS", "SUCCESS", 2));

        refundCheckTask.processPendingRefunds();

        verify(refundBillMapper).update(any(RefundBill.class), any(com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper.class));
        verify(payBillMapper).update(any(PayBill.class), any(LambdaUpdateWrapper.class));
    }

    @Test
    void 渠道确认成功但累计不足_不翻转账单() {
        when(refundBillMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(processingBill()));
        when(payBillMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(payBill());
        when(payStrategyHandler.queryRefund(anyString(), anyString()))
                .thenReturn(new RefundResult(true, "SUCCESS", "SUCCESS", 2));
        // 累计查询（处理中+已成功）返回部分金额：本次成功 60 单，但累计仅 60 < 100
        RefundBill successPart = new RefundBill();
        successPart.setRefundAmount(new BigDecimal("60.00"));
        when(refundBillMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(processingBill()))
                .thenReturn(List.of(successPart));

        refundCheckTask.processPendingRefunds();

        verify(refundBillMapper).update(any(RefundBill.class), any(com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper.class));
        verify(payBillMapper, never()).update(any(PayBill.class), any(LambdaUpdateWrapper.class));
    }

    @Test
    void 渠道仍在处理中_不更新退款单() {
        when(refundBillMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(processingBill()));
        when(payBillMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(payBill());
        when(payStrategyHandler.queryRefund(anyString(), anyString()))
                .thenReturn(new RefundResult(true, "PROCESSING", "PROCESSING", 1));

        refundCheckTask.processPendingRefunds();

        verify(refundBillMapper, never()).update(any(RefundBill.class), any(LambdaUpdateWrapper.class));
        verify(payBillMapper, never()).update(any(PayBill.class), any(LambdaUpdateWrapper.class));
    }

    @Test
    void 渠道退款失败_置终态不再轮询() {
        when(refundBillMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(processingBill()));
        when(payBillMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(payBill());
        when(payStrategyHandler.queryRefund(anyString(), anyString()))
                .thenReturn(new RefundResult(false, "CLOSED", "CLOSED", null));

        refundCheckTask.processPendingRefunds();

        verify(refundBillMapper).update(any(RefundBill.class), any(LambdaUpdateWrapper.class));
        verify(payBillMapper, never()).update(any(PayBill.class), any(LambdaUpdateWrapper.class));
    }

    @Test
    void 渠道确认成功但已确认累计含在途未达全额_不翻转账单() {
        when(refundBillMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(processingBill()))
                .thenReturn(List.of(confirmed60(), processing40()));
        when(payBillMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(payBill());
        when(payStrategyHandler.queryRefund(anyString(), anyString()))
                .thenReturn(new RefundResult(true, "SUCCESS", "SUCCESS", 2));

        refundCheckTask.processPendingRefunds();

        // 本次确认 60，存量含在途 40：已确认累计 60 < 100，不翻转账单
        // （在途单可能失败，账单保持 PAY 可继续退，避免少退）
        verify(refundBillMapper).update(any(RefundBill.class), any(com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper.class));
        verify(payBillMapper, never()).update(any(PayBill.class), any(LambdaUpdateWrapper.class));
    }

    @Test
    void 账单不存在_跳过该退款单() {
        when(refundBillMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(processingBill()));
        when(payBillMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);

        refundCheckTask.processPendingRefunds();

        verify(payStrategyHandler, never()).queryRefund(anyString(), anyString());
    }

    @Test
    void 受理待确认超过24小时且渠道返回unknown_上报stale告警指标() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ReflectionTestUtils.setField(refundCheckTask, "meterRegistry", registry);

        RefundBill staleAccepted = processingBill();
        staleAccepted.setRefundStatus(RefundStatus.REFUND_ACCEPT.getCode());
        staleAccepted.setCreateTime(new Date(System.currentTimeMillis() - TimeUnit.HOURS.toMillis(25L)));

        when(refundBillMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(staleAccepted));
        when(payBillMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(payBill());
        when(payStrategyHandler.queryRefund(anyString(), anyString()))
                .thenReturn(RefundResult.unknown(null, "network timeout"));

        refundCheckTask.processPendingRefunds();

        assertEquals(1.0,
                registry.counter(Metrics.PAY_REFUND_CHECK_TOTAL, Metrics.RESULT, Metrics.RESULT_STALE).count());
        assertEquals(1.0,
                registry.counter(Metrics.PAY_REFUND_CHECK_TOTAL, Metrics.RESULT, Metrics.RESULT_UNKNOWN).count());
        verify(refundBillMapper, never()).update(any(RefundBill.class), any(LambdaUpdateWrapper.class));
    }

    @Test
    void 受理待确认超过24小时且渠道返回处理中_上报stale告警指标() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ReflectionTestUtils.setField(refundCheckTask, "meterRegistry", registry);

        RefundBill staleAccepted = processingBill();
        staleAccepted.setRefundStatus(RefundStatus.REFUND_ACCEPT.getCode());
        staleAccepted.setCreateTime(new Date(System.currentTimeMillis() - TimeUnit.HOURS.toMillis(25L)));

        when(refundBillMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(staleAccepted));
        when(payBillMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(payBill());
        when(payStrategyHandler.queryRefund(anyString(), anyString()))
                .thenReturn(new RefundResult(true, "PROCESSING", "PROCESSING", RefundStatus.REFUND_PROCESSING.getCode()));

        refundCheckTask.processPendingRefunds();

        assertEquals(1.0,
                registry.counter(Metrics.PAY_REFUND_CHECK_TOTAL, Metrics.RESULT, Metrics.RESULT_STALE).count());
        assertEquals(1.0,
                registry.counter(Metrics.PAY_REFUND_CHECK_TOTAL, Metrics.RESULT, Metrics.RESULT_PROCESSING).count());
        verify(refundBillMapper, never()).update(any(RefundBill.class), any(LambdaUpdateWrapper.class));
    }
}