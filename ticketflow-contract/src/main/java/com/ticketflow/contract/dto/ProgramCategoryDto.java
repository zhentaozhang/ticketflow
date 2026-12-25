package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 节目类型 dto
 */
@Data
@Schema(description = "节目类型")
public class ProgramCategoryDto {
    
    @Schema(description = "1:一级种类 2:二级种类")
    @NotNull
    private Integer type;
}