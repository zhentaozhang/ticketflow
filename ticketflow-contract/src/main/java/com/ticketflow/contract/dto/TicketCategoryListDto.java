package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.Collection;

/**
 * 节目票档集合 dto
 */
@Data
@Schema(description = "节目票档集合")
public class TicketCategoryListDto {
    
    @Schema(description = "节目id")
    @NotNull
    private Long programId;

    @Schema(description = "票档id集合")
    @NotNull
    private Collection<Long> ticketCategoryIdList;
}