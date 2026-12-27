package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 候补兑现支付账单登记请求（内部调用）。
 */
@Data
public class WaitlistPayBillDto {

    @Schema(description = "候补兑现预生成的订单号")
    private String orderNumber;

    @Schema(description = "支付金额（与候补订单总价一致）")
    private BigDecimal amount;

    @Schema(description = "账单标题")
    private String subject;
}
