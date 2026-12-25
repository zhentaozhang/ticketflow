package com.ticketflow.pay.controller;

import com.ticketflow.api.ApiResponse;
import lombok.RequiredArgsConstructor;
import com.ticketflow.contract.dto.NotifyDto;
import com.ticketflow.contract.dto.PayDto;
import com.ticketflow.contract.dto.RefundDto;
import com.ticketflow.contract.dto.RefundStatusDto;
import com.ticketflow.contract.dto.TradeCheckDto;
import com.ticketflow.contract.dto.WaitlistPayBillDto;
import com.ticketflow.pay.service.PayService;
import com.ticketflow.contract.vo.NotifyVo;
import com.ticketflow.contract.vo.RefundStatusVo;
import com.ticketflow.contract.vo.TradeCheckVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 支付 API——支付请求/异步通知/退款/交易查询
 */
@RestController
@RequestMapping("/pay")
@Tag(name = "pay", description = "支付")
@RequiredArgsConstructor
public class PayController {

    private final PayService payService;
    @Operation(summary = "支付（feign微服务调用，不直接暴漏给前端）")
    @PostMapping(value = "/common/pay")
    public ApiResponse<String> commonPay(@Valid @RequestBody PayDto payDto) {
        return ApiResponse.ok(payService.commonPay(payDto));
    }

    @Operation(summary = "支付后回调通知（feign微服务调用，不直接暴漏给前端）")
    @PostMapping(value = "/notify")
    public ApiResponse<NotifyVo> notify(@Valid @RequestBody NotifyDto notifyDto) {
        return ApiResponse.ok(payService.notify(notifyDto));
    }

    @Operation(summary = "支付状态查询")
    @PostMapping(value = "/trade/check")
    public ApiResponse<TradeCheckVo> tradeCheck(@Valid @RequestBody TradeCheckDto tradeCheckDto) {
        return ApiResponse.ok(payService.tradeCheck(tradeCheckDto));
    }

    @Operation(summary = "退款")
    @PostMapping(value = "/refund")
    public ApiResponse<String> refund(@Valid @RequestBody RefundDto refundDto) {
        return ApiResponse.ok(payService.refund(refundDto));
    }

    @Operation(summary = "退款单状态查询（refundStatus=2 才是钱已退给用户）")
    @PostMapping(value = "/refund/status")
    public ApiResponse<RefundStatusVo> refundStatus(@Valid @RequestBody RefundStatusDto refundStatusDto) {
        return ApiResponse.ok(payService.refundStatus(refundStatusDto));
    }

    @Operation(summary = "候补预授权兑现登记已支付账单（内部调用）")
    @PostMapping(value = "/interior/waitlist/record")
    public ApiResponse<Boolean> recordWaitlistPaidBill(@RequestBody WaitlistPayBillDto dto) {
        return ApiResponse.ok(payService.recordWaitlistPaidBill(dto));
    }
}
