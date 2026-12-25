package com.ticketflow.contract.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;

/**
 * 交易状态查询 vo
 */
@Data
@Schema(description = "交易状态结果")
public class TradeCheckVo implements Serializable {
    
    @Serial
    private static final long serialVersionUID = 1L;
    
    @Schema(description = "是否成功")
    private boolean success;
    
    @Schema(description = "支付账单状态")
    private Integer payBillStatus;
    
    @Schema(description = "商户订单号")
    private String outTradeNo;

    @Schema(description = "渠道交易凭证号")
    private String tradeNumber;
    
    @Schema(description = "支付金额")
    private BigDecimal totalAmount;
}
