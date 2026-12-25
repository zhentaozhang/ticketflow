package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;

/**
 * 订单支付 dto
 */
@Data
@Schema(description = "订单支付")
public class OrderPayDto implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "支付平台 1：小程序  2：H5  3：pc网页  4：app")
    @NotNull
    private Integer platform;
    
    @Schema(description = "订单编号")
    @NotNull
    private Long orderNumber;
    
    @Schema(description = "订单标题")
    @NotBlank
    private String subject;
    
    @Schema(description = "价格")
    @NotNull
    private BigDecimal price;
    
    @Schema(description = "支付渠道 alipay：支付宝 wx：微信")
    @NotBlank
    private String channel;

    @Schema(description = "支付种类 1节目")
    @NotNull
    private Integer payBillType;
}