package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;

/**
 * 座位 dto
 */
@Data
@Schema(description = "座位")
public class SeatDto implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;
    
    @Schema(description = "座位id")
    @NotNull
    private Long id;
    
    @Schema(description = "节目票档id")
    @NotNull
    private Long ticketCategoryId;
    
    @Schema(description = "排号")
    @NotNull
    private Integer rowCode;
    
    @Schema(description = "列号")
    @NotNull
    private Integer colCode;
    
    @Schema(description = "座位类型")
    private Integer seatType;
    
    @Schema(description = "座位价格")
    @NotNull
    private BigDecimal price;

    @Schema(description = "购票人id")
    private Long ticketUserId;
}