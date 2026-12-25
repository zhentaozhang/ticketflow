package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 订单支付后状态检查 dto
 */
@Data
@Schema(description = "订单支付后状态检查")
public class OrderPayCheckDto {
    
    @Schema(description = "订单编号")
    @NotNull
    private Long orderNumber;
    
    @Schema(description = "支付方式1.支付宝 2.微信")
    @NotNull
    private Integer payChannelType;
}