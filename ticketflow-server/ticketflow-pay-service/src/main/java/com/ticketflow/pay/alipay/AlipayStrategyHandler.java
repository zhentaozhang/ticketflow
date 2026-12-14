package com.ticketflow.pay.alipay;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.alipay.api.AlipayApiException;
import com.alipay.api.AlipayClient;
import com.alipay.api.AlipayConstants;
import com.alipay.api.internal.util.AlipaySignature;
import com.alipay.api.request.AlipayTradePagePayRequest;
import com.alipay.api.request.AlipayTradeQueryRequest;
import com.alipay.api.request.AlipayTradeFastpayRefundQueryRequest;
import com.alipay.api.request.AlipayTradeRefundRequest;
import com.alipay.api.response.AlipayTradePagePayResponse;
import com.alipay.api.response.AlipayTradeQueryResponse;
import com.alipay.api.response.AlipayTradeFastpayRefundQueryResponse;
import com.alipay.api.response.AlipayTradeRefundResponse;
import com.ticketflow.entity.PayBill;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.PayBillStatus;
import com.ticketflow.enums.PayChannel;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.pay.PayResult;
import com.ticketflow.pay.PayStrategyHandler;
import com.ticketflow.pay.RefundResult;
import com.ticketflow.pay.TradeResult;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;
import java.util.Map;

/**
 * 支付宝支付策略实现——对接支付宝电脑网站支付。
 *
 * 使用 alipay-sdk-java，支持：
 *   pay()       → AlipayTradePagePayRequest（页面跳转）
 *   refund()    → AlipayTradeRefundRequest
 *   tradeCheck() → AlipayTradeQueryRequest
 *
 * 异步通知在 PayService 中校验 AlipaySignature.rsaCheckV1
 */
@Slf4j
@AllArgsConstructor
public class AlipayStrategyHandler implements PayStrategyHandler {

    /** 渠道侧「交易不存在」：明确的"还没付"，不是查询失败。 */
    private static final String TRADE_NOT_EXIST_SUB_CODE = "ACQ.TRADE_NOT_EXIST";

    /**
     * 明确拒绝退款的渠道子码：这些情况下钱不可能退出去，
     * 必须给退款单一个终态出口（否则会一直按 unknown 停在待确认里）。
     */
    private static final java.util.Set<String> EXPLICIT_REFUND_REJECT_SUB_CODES = java.util.Set.of(
            "ACQ.REFUND_AMT_NOT_EQUAL_TOTAL",
            "ACQ.TRADE_STATUS_ERROR",
            "ACQ.TRADE_HAS_FINISHED",
            "ACQ.REFUND_FEE_ERROR");

    /**
     * 支付宝的SDK
     * */
    private final AlipayClient alipayClient;
    
    /**
     * 支付宝相关配置
     * */
    private final AlipayProperties aliPayProperties;
    
    @Override
    public PayResult pay(String outTradeNo, BigDecimal price, String subject, String notifyUrl, String returnUrl){
        try {
            AlipayTradePagePayRequest request = new AlipayTradePagePayRequest();
            //异步接收地址，仅支持http/https，公网可访问
            request.setNotifyUrl(notifyUrl);
            //同步跳转地址，仅支持http/https
            request.setReturnUrl(returnUrl);
            //必传参数
            JSONObject bizContent = new JSONObject();
            //商户订单号，商家自定义，保持唯一性
            bizContent.put("out_trade_no", outTradeNo);
            //支付金额，最小值0.01元
            bizContent.put("total_amount", price);
            //订单标题，不可使用特殊符号
            bizContent.put("subject", subject);
            //电脑网站支付场景固定传值FAST_INSTANT_TRADE_PAY
            bizContent.put("product_code", "FAST_INSTANT_TRADE_PAY");
            request.setBizContent(bizContent.toString());
            AlipayTradePagePayResponse response = alipayClient.pageExecute(request,"POST");
            return new PayResult(response.isSuccess(),response.getBody());
        }catch (Exception e) {
           log.error("alipay pay error",e);
           throw new TicketFlowFrameException(BaseCode.PAY_ERROR);
        }
    }
    
    @Override
    public boolean signVerify(final Map<String, String> params) {
        try {
            return AlipaySignature.rsaCheckV1(
                    params,
                    aliPayProperties.getAlipayPublicKey(),
                    AlipayConstants.CHARSET_UTF8,
                    //调用SDK验证签名
                    AlipayConstants.SIGN_TYPE_RSA2);
        }catch (Exception e) {
            log.error("alipay sign verify error",e);
            return false;
        }
        
    }
    
    @Override
    public boolean dataVerify(final Map<String, String> params, PayBill payBill) {
        //2 判断 total_amount 是否确实为该订单的实际金额（即商户订单创建时的金额）
        String totalAmount = params.get("total_amount");
        if (totalAmount == null) {
            log.error("回调缺少金额 total_amount");
            return false;
        }
        BigDecimal notifyPayAmount;
        try {
            notifyPayAmount = new BigDecimal(totalAmount);
        } catch (NumberFormatException e) {
            log.error("回调金额格式错误 total_amount : {}", totalAmount);
            return false;
        }
        BigDecimal payAmount = payBill.getPayAmount();
        if (notifyPayAmount.compareTo(payAmount) != 0) {
            log.error("回调金额和账单支付金额不一致 回调金额 : {}, 账单支付金额 : {}",notifyPayAmount,payAmount);
            return false;
        }
        //3 校验通知中的 seller_id（或者 seller_email) 是否为 out_trade_no 这笔单据的对应的操作方
        String notifySellerId = params.get("seller_id");
        String alipaySellerId = aliPayProperties.getSellerId();
        if (!alipaySellerId.equals(notifySellerId)) {
            log.error("回调商户pid和已配置商户pid不一致 回调商户pid : {}, 已配置商户pid : {}",notifySellerId,alipaySellerId);
            return false;
        }
        //4 验证 app_id 是否为该商户本身
        String notifyAppId = params.get("app_id");
        String alipayAppId = aliPayProperties.getAppId();
        if(!alipayAppId.equals(notifyAppId)){
            log.error("回调appId和已配置appId不一致 回调appId : {}, 已配置appId : {}",notifyAppId,alipayAppId);
            return false;
        }
        //在支付宝的业务通知中，只有交易通知状态为 TRADE_SUCCESS时，支付宝才会认定为买家付款成功
        String tradeStatus = params.get("trade_status");
        if(!AlipayTradeStatus.TRADE_SUCCESS.getValue().equals(tradeStatus)){
            log.error("支付未成功 tradeStatus : {}",tradeStatus);
            return false;
        }
        return true;
    }
    
    /**
     * 查询渠道交易状态。
     *
     * @return 不向调用方抛异常：网络/系统异常统一返回 {@code success=false}（未知），由调用方决定是否重试；
     *         {@code ACQ.TRADE_NOT_EXIST} 是明确的「未支付」而非失败，此时 success=true、
     *         金额为 null，调用方需跳过金额比对
     */
    @Override
    public TradeResult queryTrade(String outTradeNo) {
        String successCode = "10000";
        String successMsg = "Success";
        TradeResult tradeResult = new TradeResult();
        tradeResult.setSuccess(false);
        try {
            //构建查询参数，将订单号放入，调用SDK查询
            AlipayTradeQueryRequest request = new AlipayTradeQueryRequest();
            JSONObject bizContent = new JSONObject();
            bizContent.put("out_trade_no", outTradeNo);
            request.setBizContent(bizContent.toString());
            AlipayTradeQueryResponse response = alipayClient.execute(request);
            if (response.isSuccess()) {
                JSONObject jsonResponse = JSON.parseObject(response.getBody());
                JSONObject alipayTradeQueryResponse = jsonResponse.getJSONObject("alipay_trade_query_response");
                String code = alipayTradeQueryResponse.getString("code");
                String msg = alipayTradeQueryResponse.getString("msg");
                //如果调用成功
                if (successCode.equals(code) && successMsg.equals(msg)) {
                    tradeResult.setSuccess(true);
                    //订单编号
                    tradeResult.setOutTradeNo(alipayTradeQueryResponse.getString("out_trade_no"));
                    // 渠道交易号：与商户订单号不同，是支付宝侧赔付/对账的凭证
                    tradeResult.setTradeNumber(alipayTradeQueryResponse.getString("trade_no"));
                    //支付金额
                    tradeResult.setTotalAmount(new BigDecimal(alipayTradeQueryResponse.getString("total_amount")));
                    //账单状态，需将支付的状态转换为对应的支付服务中账单状态
                    tradeResult.setPayBillStatus(convertPayBillStatus(alipayTradeQueryResponse.getString("trade_status")));
                    return tradeResult;
                }
            } else {
                // ACQ.TRADE_NOT_EXIST：用户还没扫码/从未创建交易，支付宝侧根本没有这笔单。
                // 这是一个「明确的未支付」结论，不是查询失败。旧实现把它落进 else → success=false，
                // 调用方只能报错，用户点「我已支付」收到的是错误而不是「未支付」——
                // 这是当前最高频的用户可见故障面。
                String subCode = response.getSubCode();
                if (TRADE_NOT_EXIST_SUB_CODE.equals(subCode)) {
                    tradeResult.setSuccess(true);
                    tradeResult.setOutTradeNo(outTradeNo);
                    tradeResult.setPayBillStatus(PayBillStatus.NO_PAY.getCode());
                    // 渠道侧没有金额可对：保持 null，调用方（tradeCheck）会跳过金额比对
                    return tradeResult;
                }
                log.error("支付宝交易查询结果失败 response : {}", JSON.toJSONString(response));
            }
        }catch (Exception e) {
            log.error("alipay trade query error",e);
        }
        return tradeResult;
    }
    
    @Override
    public RefundResult refund(String outTradeNo, BigDecimal price, BigDecimal originalAmount, String reason, String outRefundNo) {
        AlipayTradeRefundRequest request = new AlipayTradeRefundRequest();
        JSONObject bizContent = new JSONObject();
        bizContent.put("out_trade_no", outTradeNo);
        bizContent.put("refund_amount", price);
        bizContent.put("refund_reason", reason);
        // 退款单号作为幂等键：同一单号重复请求支付宝返回原结果，且作为退款查询依据
        bizContent.put("out_request_no", outRefundNo);
        
        request.setBizContent(bizContent.toString());
        try {
            AlipayTradeRefundResponse response = alipayClient.execute(request);
            if (!response.isSuccess()) {
                // 失败响应里既有"业务明确拒绝"，也有"系统繁忙/网络抖动"。
                // 明确拒绝（金额超过可退、交易状态不允许）不可能退钱，置失败让上层用同一幂等键重入；
                // 其余按未知处理：退款单保持 0 态，由确认任务查询，
                // 绝不能因为一次系统错误把可能已经退出去的钱记成失败。
                String subCode = response.getSubCode();
                if (EXPLICIT_REFUND_REJECT_SUB_CODES.contains(subCode)) {
                    log.error("支付宝明确拒绝退款，置失败可重入 subCode : {} response : {}",
                            subCode, JSON.toJSONString(response));
                    return new RefundResult(false, response.getBody(), subCode, null);
                }
                log.error("支付宝退款结果未知，保持受理态待确认 response : {}", JSON.toJSONString(response));
                return RefundResult.unknown(response.getBody(), response.getMsg());
            }
            // 支付宝退款同步返回结果，受理即成功
            return new RefundResult(true, response.getBody(), response.getMsg(), 2);
        } catch (AlipayApiException e) {
            log.error("alipay refund error", e);
            throw new TicketFlowFrameException(BaseCode.REFUND_ERROR);
        }
    }

    /**
     * 按退款单号查询退款结果。
     *
     * @return 只有明确失败（REFUND_FAIL/REFUND_CLOSED 或渠道侧交易不存在）才返回失败态，
     *         查询无结论时返回 unknown，调用方必须保持退款单原状态、下轮再查；
     *         渠道调用本身异常时抛 {@link TicketFlowFrameException}（与 refund 一致），本轮按失败处理
     */
    @Override
    public RefundResult queryRefund(String outTradeNo, String outRefundNo) {
        AlipayTradeFastpayRefundQueryRequest request = new AlipayTradeFastpayRefundQueryRequest();
        JSONObject bizContent = new JSONObject();
        bizContent.put("out_trade_no", outTradeNo);
        bizContent.put("out_request_no", outRefundNo);
        request.setBizContent(bizContent.toString());
        try {
            AlipayTradeFastpayRefundQueryResponse response = alipayClient.execute(request);
            if (!response.isSuccess()) {
                // 查询失败 ≠ 退款失败：可能是查询接口自身超时/限流。
                // 未知态必须保持退款单原状态，下一轮继续查；只有明确 REFUND_FAIL/REFUND_CLOSED 才置失败。
                // 唯一例外是 ACQ.TRADE_NOT_EXIST：渠道侧连交易都没有，退款不可能成功，
                // 这类 0 态单如果一直按未知处理会无限期停在待确认里，必须给它一个终态出口。
                String subCode = response.getSubCode();
                if (TRADE_NOT_EXIST_SUB_CODE.equals(subCode)) {
                    log.error("支付宝退款查询：渠道侧交易不存在，按明确失败处理 response : {}",
                            JSON.toJSONString(response));
                    return new RefundResult(false, response.getBody(), subCode, null);
                }
                log.error("支付宝退款查询结果未知 response : {}", JSON.toJSONString(response));
                return RefundResult.unknown(response.getBody(), response.getMsg());
            }
            JSONObject jsonResponse = JSON.parseObject(response.getBody());
            JSONObject alipayTradeFastpayRefundQueryResponse =
                    jsonResponse.getJSONObject("alipay_trade_fastpay_refund_query_response");
            String refundStatus = alipayTradeFastpayRefundQueryResponse.getString("refund_status");
            if ("REFUND_SUCCESS".equals(refundStatus)) {
                return new RefundResult(true, response.getBody(), refundStatus, 2);
            }
            if ("REFUND_PROCESSING".equals(refundStatus)) {
                return new RefundResult(true, response.getBody(), refundStatus, 1);
            }
            if ("REFUND_FAIL".equals(refundStatus) || "REFUND_CLOSED".equals(refundStatus)) {
                // 渠道明确失败/关闭：钱没有退出去，可以置失败终态并允许同一幂等键重入。
                log.error("支付宝退款明确失败 refundStatus : {}", refundStatus);
                return new RefundResult(false, response.getBody(), refundStatus, null);
            }
            // 状态缺失或无法识别：未知，保持原状态继续查。
            log.error("支付宝退款状态无法判定 refundStatus : {}", refundStatus);
            return RefundResult.unknown(response.getBody(), refundStatus);
        } catch (AlipayApiException e) {
            log.error("alipay refund query error, outRefundNo : {}", outRefundNo, e);
            throw new TicketFlowFrameException(BaseCode.REFUND_ERROR);
        }
    }
    
    @Override
    public String getChannel() {
        return PayChannel.ALIPAY.getValue();
    }
    
    /**
     * 转换账单状态
     * */
    private Integer convertPayBillStatus(String tradeStatus){
        if (AlipayTradeStatus.WAIT_BUYER_PAY.getValue().equals(tradeStatus)) {
            return PayBillStatus.NO_PAY.getCode();
        } else if (AlipayTradeStatus.TRADE_CLOSED.getValue().equals(tradeStatus)) {
            return PayBillStatus.CANCEL.getCode();
        } else if (AlipayTradeStatus.TRADE_SUCCESS.getValue().equals(tradeStatus) || 
                AlipayTradeStatus.TRADE_FINISHED.getValue().equals(tradeStatus)) {
            return PayBillStatus.PAY.getCode();
        }
        throw new TicketFlowFrameException(BaseCode.ALIPAY_TRADE_STATUS_NOT_EXIST);
    }
}
