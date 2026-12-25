package com.ticketflow.contract.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 节目票档详情 Vo
 */
@Data
@Schema(description = "节目票档详情")
public class TicketCategoryDetailVo {

    @Schema(description = "节目票档id")
    private Long id;
    
    @Schema(description = "节目表id")
    private Long programId;
    
    @Schema(description = "介绍")
    private String introduce;
    
    @Schema(description = "价格")
    private BigDecimal price;
    
    @Schema(description = "总数量")
    private Long totalNumber;
    
    @Schema(description = "剩余数量")
    private Long remainNumber;

}