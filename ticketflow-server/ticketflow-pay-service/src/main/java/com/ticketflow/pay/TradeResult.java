package com.ticketflow.pay;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 交易状态查询结果。封装向支付平台查询的交易状态数据。
 */
@Data
public class TradeResult {
    
    private boolean success;
    
    private Integer payBillStatus;
    
    private String outTradeNo;
    
    /** 渠道交易凭证号（支付宝 trade_no），对账与客服排查的唯一渠道侧标识。 */
    private String tradeNumber;

    private BigDecimal totalAmount;
}
