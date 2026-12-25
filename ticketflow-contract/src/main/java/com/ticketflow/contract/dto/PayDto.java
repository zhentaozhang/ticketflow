package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;

/**
 * 支付 dto
 */
@Data
@Schema(description = "支付")
public class PayDto implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "支付平台 1：小程序  2：H5  3：pc网页  4：app")
    @NotNull
    private Integer platform;
    
    @Schema(description = "订单号")
    @NotBlank
    private String orderNumber;
    
    @Schema(description = "订单标题")
    @NotBlank
    private String subject;
    
    @Schema(description = "价格")
    @NotNull
    private BigDecimal price;
    
    @Schema(description = "支付渠道 alipay：支付宝 wx：微信")
    @NotNull
    private String channel;

    @Schema(description = "支付种类")
    @NotNull
    private Integer payBillType;
    
    @Schema(description = "支付成功后通知接口地址")
    @NotBlank
    private String notifyUrl;
    
    @Schema(description = "支付成功后跳转页面")
    @NotBlank
    private String returnUrl;
}