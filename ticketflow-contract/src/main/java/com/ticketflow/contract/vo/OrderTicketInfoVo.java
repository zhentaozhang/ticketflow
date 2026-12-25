package com.ticketflow.contract.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 购票订单信息 vo
 */
@Data
@Schema(description = "购票订单信息")
public class OrderTicketInfoVo {
    
    @Schema(description = "座位信息")
    private String seatInfo;
    
    @Schema(description = "单价")
    private BigDecimal price;
    
    @Schema(description = "数量")
    private Integer quantity;

    @Schema(description = "小计")
    private BigDecimal relPrice;
    
}
