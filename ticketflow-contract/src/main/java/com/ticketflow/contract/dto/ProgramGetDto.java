package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 节目查询 dto
 */
@Data
@Schema(description = "节目")
public class ProgramGetDto{
    
    @Schema(description = "id")
    @NotNull
    private Long id;
}