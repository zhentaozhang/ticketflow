package com.ticketflow.contract.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 支付回调结果 vo
 */
@Data
@Schema(description = "交易状态结果")
public class NotifyVo implements Serializable {
    
    @Serial
    private static final long serialVersionUID = 1L;
    
    @Schema(description = "商户订单号")
    private String outTradeNo;
    
    @Schema(description = "回调返回结果")
    private String payResult;
}
