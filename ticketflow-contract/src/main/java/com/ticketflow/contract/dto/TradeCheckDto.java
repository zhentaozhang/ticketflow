package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.io.Serializable;

/**
 * 交易状态 dto
 */
@Data
@Schema(description = "交易状态入参")
public class TradeCheckDto implements Serializable {
    
    @Schema(description = "商户订单号")
    @NotBlank
    private String outTradeNo;
    
    @Schema(description = "支付渠道 alipay：支付宝 wx：微信")
    @NotBlank
    private String channel;
}