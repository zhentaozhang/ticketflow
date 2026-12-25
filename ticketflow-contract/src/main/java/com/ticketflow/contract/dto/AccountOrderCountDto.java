package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 账户下某个节目的订单数量 dto
 */
@Data
@Schema(description = "账户下某个节目的订单数量")
public class AccountOrderCountDto {
    
    @Schema(description = "用户id")
    @NotNull
    private Long userId;
    
    @Schema(description = "节目id")
    @NotNull
    private Long programId;
}