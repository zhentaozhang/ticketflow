package com.ticketflow.pay.alipay;

import com.alipay.api.AlipayClient;
import com.alipay.api.request.AlipayTradeFastpayRefundQueryRequest;
import com.alipay.api.request.AlipayTradeQueryRequest;
import com.alipay.api.request.AlipayTradeRefundRequest;
import com.alipay.api.response.AlipayTradeFastpayRefundQueryResponse;
import com.alipay.api.response.AlipayTradeQueryResponse;
import com.alipay.api.response.AlipayTradeRefundResponse;
import com.ticketflow.pay.entity.PayBill;
import com.ticketflow.enums.PayBillStatus;
import com.ticketflow.pay.RefundResult;
import com.ticketflow.pay.TradeResult;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 支付宝策略测试：回调数据校验（金额、sellerId、appId、交易状态）的各拒绝分支。
 */
class AlipayStrategyHandlerTest {

    private AlipayStrategyHandler handler;

    @BeforeEach
    void setUp() {
        AlipayProperties properties = new AlipayProperties();
        properties.setAppId("2021000000000000");
        properties.setSellerId("2088000000000000");
        // dataVerify 依赖 AlipayClient 参与验签/网络请求，传 null 即可
        handler = new AlipayStrategyHandler(null, properties);
    }

    private PayBill payBill(String amount) {
        PayBill payBill = new PayBill();
        payBill.setPayAmount(new BigDecimal(amount));
        return payBill;
    }

    private Map<String, String> alipayParams(String totalAmount, String sellerId, String appId, String tradeStatus) {
        Map<String, String> params = new HashMap<>();
        params.put("total_amount", totalAmount);
        params.put("seller_id", sellerId);
        params.put("app_id", appId);
        params.put("trade_status", tradeStatus);
        return params;
    }

    @Test
    void dataVerify_金额一致_通过() {
        assertTrue(handler.dataVerify(alipayParams("1.00", "2088000000000000", "2021000000000000", "TRADE_SUCCESS"),
                payBill("1.00")));
    }

    @Test
    void dataVerify_金额不一致_拒绝() {
        assertFalse(handler.dataVerify(alipayParams("2.00", "2088000000000000", "2021000000000000", "TRADE_SUCCESS"),
                payBill("1.00")));
    }

    @Test
    void dataVerify_缺少金额_拒绝() {
        assertFalse(handler.dataVerify(alipayParams(null, "2088000000000000", "2021000000000000", "TRADE_SUCCESS"),
                payBill("1.00")));
    }

    @Test
    void dataVerify_金额格式错误_拒绝() {
        assertFalse(handler.dataVerify(alipayParams("abc", "2088000000000000", "2021000000000000", "TRADE_SUCCESS"),
                payBill("1.00")));
    }

    @Test
    void dataVerify_sellerId不一致_拒绝() {
        assertFalse(handler.dataVerify(alipayParams("1.00", "attacker-seller", "2021000000000000", "TRADE_SUCCESS"),
                payBill("1.00")));
    }

    @Test
    void dataVerify_缺少sellerId_拒绝() {
        assertFalse(handler.dataVerify(alipayParams("1.00", null, "2021000000000000", "TRADE_SUCCESS"),
                payBill("1.00")));
    }

    @Test
    void dataVerify_appId不一致_拒绝() {
        assertFalse(handler.dataVerify(alipayParams("1.00", "2088000000000000", "attacker-appid", "TRADE_SUCCESS"),
                payBill("1.00")));
    }

    @Test
    void dataVerify_缺少appId_拒绝() {
        assertFalse(handler.dataVerify(alipayParams("1.00", "2088000000000000", null, "TRADE_SUCCESS"),
                payBill("1.00")));
    }

    @Test
    void dataVerify_交易状态非TRADE_SUCCESS_拒绝() {
        assertFalse(handler.dataVerify(alipayParams("1.00", "2088000000000000", "2021000000000000", "TRADE_FINISHED"),
                payBill("1.00")));
    }

    @Test
    void dataVerify_缺少交易状态_拒绝() {
        assertFalse(handler.dataVerify(alipayParams("1.00", "2088000000000000", "2021000000000000", null),
                payBill("1.00")));
    }

    // ==================== 渠道子码映射 ====================
    // 这些用例守的是「用户点『我已支付』必报错」那条最高频故障：
    // 未付款时支付宝返回 ACQ.TRADE_NOT_EXIST，必须判为明确的未支付，不能当查询失败抛异常。

    @Test
    void queryTrade_交易不存在_返回未支付而不是失败() throws Exception {
        AlipayClient client = mock(AlipayClient.class);
        AlipayTradeQueryResponse response = new AlipayTradeQueryResponse();
        response.setCode("40004");
        response.setMsg("Business Failed");
        response.setSubCode("ACQ.TRADE_NOT_EXIST");
        response.setBody("{\"alipay_trade_query_response\":{}}");
        when(client.execute(any(AlipayTradeQueryRequest.class))).thenReturn(response);
        AlipayStrategyHandler alipayHandler = new AlipayStrategyHandler(client, properties());

        TradeResult result = alipayHandler.queryTrade("20260804000000000001");

        assertTrue(result.isSuccess(), "交易不存在是明确的未支付结论，不能当查询失败");
        assertEquals(PayBillStatus.NO_PAY.getCode(), result.getPayBillStatus());
        assertNull(result.getTotalAmount(), "交易不存在时渠道没有金额可对，必须留空由调用方跳过比对");
    }

    @Test
    void queryTrade_其它业务失败_仍按查询失败处理() throws Exception {
        AlipayClient client = mock(AlipayClient.class);
        AlipayTradeQueryResponse response = new AlipayTradeQueryResponse();
        response.setCode("40004");
        response.setMsg("Business Failed");
        response.setSubCode("ACQ.SYSTEM_ERROR");
        when(client.execute(any(AlipayTradeQueryRequest.class))).thenReturn(response);
        AlipayStrategyHandler alipayHandler = new AlipayStrategyHandler(client, properties());

        TradeResult result = alipayHandler.queryTrade("20260804000000000001");

        assertFalse(result.isSuccess(), "只有 TRADE_NOT_EXIST 才是可判定的未支付，其它子码不能冒充结论");
    }

    @Test
    void refund_明确拒绝_置失败可重入() throws Exception {
        AlipayClient client = mock(AlipayClient.class);
        AlipayTradeRefundResponse response = new AlipayTradeRefundResponse();
        response.setCode("40004");
        response.setMsg("Business Failed");
        response.setSubCode("ACQ.REFUND_AMT_NOT_EQUAL_TOTAL");
        when(client.execute(any(AlipayTradeRefundRequest.class))).thenReturn(response);
        AlipayStrategyHandler alipayHandler = new AlipayStrategyHandler(client, properties());

        RefundResult result = alipayHandler.refund("20260804000000000001", new BigDecimal("50.00"),
                new BigDecimal("100.00"), "取消订单退款", "closed-refund:1:50.00");

        assertFalse(result.isSuccess());
        assertFalse(result.isUnknown(), "明确拒绝必须给出终态，否则退款单永远停在待确认里");
    }

    @Test
    void refund_系统繁忙_保持未知() throws Exception {
        AlipayClient client = mock(AlipayClient.class);
        AlipayTradeRefundResponse response = new AlipayTradeRefundResponse();
        response.setCode("20000");
        response.setMsg("Service Currently Unavailable");
        response.setSubCode("ACQ.SYSTEM_ERROR");
        when(client.execute(any(AlipayTradeRefundRequest.class))).thenReturn(response);
        AlipayStrategyHandler alipayHandler = new AlipayStrategyHandler(client, properties());

        RefundResult result = alipayHandler.refund("20260804000000000001", new BigDecimal("50.00"),
                new BigDecimal("100.00"), "取消订单退款", "closed-refund:1:50.00");

        assertTrue(result.isUnknown(), "系统繁忙时钱可能已退出，必须保持未知态等确认任务");
    }

    @Test
    void queryRefund_交易不存在_给出终态而不是无限待确认() throws Exception {
        AlipayClient client = mock(AlipayClient.class);
        AlipayTradeFastpayRefundQueryResponse response = new AlipayTradeFastpayRefundQueryResponse();
        response.setCode("40004");
        response.setMsg("Business Failed");
        response.setSubCode("ACQ.TRADE_NOT_EXIST");
        when(client.execute(any(AlipayTradeFastpayRefundQueryRequest.class))).thenReturn(response);
        AlipayStrategyHandler alipayHandler = new AlipayStrategyHandler(client, properties());

        RefundResult result = alipayHandler.queryRefund("20260804000000000001", "closed-refund:1:50.00");

        assertFalse(result.isSuccess());
        assertFalse(result.isUnknown(), "渠道侧连交易都没有，退款不可能成功，必须给 0 态单一个终态出口");
    }

    private AlipayProperties properties() {
        AlipayProperties properties = new AlipayProperties();
        properties.setAppId("2021000000000000");
        properties.setSellerId("2088000000000000");
        return properties;
    }

}