package com.ticketflow.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 节目座位列表 dto
 */
@Data
@Schema(description = "节目座位列表")
public class SeatListDto {
    
    @Schema(description = "节目表id")
    @NotNull
    private Long programId;
}