package com.ticketflow.contract.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 候补兑现支付账单登记请求（内部调用）。
 */
@Data
public class WaitlistPayBillDto {

    private String orderNumber;

    private BigDecimal amount;

    private String subject;
}
