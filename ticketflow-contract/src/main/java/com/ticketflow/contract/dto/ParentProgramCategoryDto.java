package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 父节目类型 dto
 */
@Data
@Schema(description = "父节目类型")
public class ParentProgramCategoryDto {
    
    @Schema(description = "父节目类型id")
    @NotNull
    private Long parentProgramCategoryId;
}