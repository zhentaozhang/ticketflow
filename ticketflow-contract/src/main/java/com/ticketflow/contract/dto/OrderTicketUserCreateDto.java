package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;
import java.util.Date;

/**
 * 购票人订单 dto
 */
@Data
@Schema(description = "购票人订单创建")
public class OrderTicketUserCreateDto {
    
    @Schema(description = "订单编号")
    @NotNull
    private Long orderNumber;
    
    @Schema(description = "节目表id")
    @NotNull
    private Long programId;
    
    @Schema(description = "用户id")
    @NotNull
    private Long userId;
    
    @Schema(description = "购票人id")
    @NotNull
    private Long ticketUserId;
    
    @Schema(description = "座位id")
    @NotNull
    private Long seatId;
    
    @Schema(description = "座位信息")
    @NotBlank
    private String seatInfo;
    
    @Schema(description = "节目票档id")
    @NotNull
    private Long ticketCategoryId;
    
    @Schema(description = "订单价格")
    @NotNull
    private BigDecimal orderPrice;
    
    @Schema(description = "生成订单时间")
    @NotNull
    private Date createOrderTime;
    
}