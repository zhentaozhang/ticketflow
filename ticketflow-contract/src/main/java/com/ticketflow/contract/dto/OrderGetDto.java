package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 订单查询 dto
 */
@Data
@Schema(description = "订单查询")
public class OrderGetDto {
    
    @Schema(description = "订单编号")
    @NotNull
    private Long orderNumber;
    
}