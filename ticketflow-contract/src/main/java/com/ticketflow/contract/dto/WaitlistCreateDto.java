package com.ticketflow.contract.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * 候补创建请求。
 */
@Data
public class WaitlistCreateDto {

    private Long programId;

    private Long ticketCategoryId;

    private Integer ticketCount;

    private Boolean requireContiguous;

    private List<Long> ticketUserIds;

    private BigDecimal totalAmount;

    private Long expireMinutes;
}
