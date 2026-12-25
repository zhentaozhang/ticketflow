package com.ticketflow.contract.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;

/**
 * 座位信息VO。节目场次的座位详情，包括区域、排号、列号、价格和状态。
 */
@Data
@Schema(description = "座位")
public class SeatVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "座位id")
    private Long id;
    
    @Schema(description = "节目表id")
    private Long programId;
    
    @Schema(description = "节目票档id")
    private Long ticketCategoryId;
    
    @Schema(description = "排号")
    private Integer rowCode;
  
    @Schema(description = "列号")
    private Integer colCode;
    
    @Schema(description = "座位类型")
    private Integer seatType;
    
    @Schema(description = "座位类型名")
    private String seatTypeName;
    
    @Schema(description = "座位价格")
    private BigDecimal price;
    
    @Schema(description = "1未售卖 2锁定 3已售卖")
    private Integer sellStatus;

    @Schema(description = "购票人id")
    private Long ticketUserId;
}