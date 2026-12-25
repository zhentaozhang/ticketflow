package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 购票人列表查询 dto
 */
@Data
@Schema(description = "购票人列表入参")
public class TicketUserListDto {
    
    @Schema(description = "用户id")
    @NotNull
    private Long userId;
}