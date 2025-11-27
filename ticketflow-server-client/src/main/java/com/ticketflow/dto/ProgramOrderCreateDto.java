package com.ticketflow.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

/**
 * 节目订单创建 dto
 */
@Data
@Schema(description = "节目订单创建")
public class ProgramOrderCreateDto {
    
    @Schema(description = "节目id")
    @NotNull
    private Long programId;
    
    @Schema(description = "用户id（由网关按登录态注入，请求体中的值会被忽略）")
    private Long userId;
    
    @Schema(description = "购票人id集合")
    @NotNull
    private List<Long> ticketUserIdList;
    
    @Schema(description = "座位")
    private List<SeatDto> seatDtoList;
    
    @Schema(description = "节目票档id(如果不选座位，那么票档id必填)")
    private Long ticketCategoryId;
    
    @Schema(description = "购买票数量(如果不选座位，那么购买票数量必填)")
    private Integer ticketCount;
}