package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
/**
 * 购票人id dto
 */
@Data
@Schema(description = "购票人id入参")
public class TicketUserIdDto {
    
    @Schema(description = "购票人id")
    @NotNull
    private Long id;
}