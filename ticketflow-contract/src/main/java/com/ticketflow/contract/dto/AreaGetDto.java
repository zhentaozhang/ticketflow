package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 地区查询 dto
 */
@Data
@Schema(description = "AreaGetDto")
public class AreaGetDto {

    @Schema(description = "地区id")
    @NotNull
    private Long id;
}