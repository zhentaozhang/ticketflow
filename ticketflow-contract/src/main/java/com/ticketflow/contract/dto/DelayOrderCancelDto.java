package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 延迟订单取消 dto
 */
@Data
@Schema(description = "延迟订单取消")
public class DelayOrderCancelDto {
    
    @Schema(description = "节目id")
    @NotNull
    private Long programId;
    
    @Schema(description = "订单编号")
    @NotNull
    private Long orderNumber;
}