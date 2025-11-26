package com.ticketflow.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

/**
 * 节目数据操作 dto
 */
@Data
@Schema(description = "节目数据操作")
public class ProgramOperateDataDto {
    
    @Schema(description = "节目id")
    @NotNull
    private Long programId;
    
    @Schema(requiredMode = RequiredMode.REQUIRED)
    @NotNull
    private List<TicketCategoryCountDto> ticketCategoryCountDtoList;
    
    @Schema(description = "座位id集合")
    @NotNull
    private List<Long> seatIdList;
    
    @Schema(description = "座位状态")
    @NotNull
    private Integer sellStatus;
    
    @Schema(description = "创建订单时的版本")
    @NotNull
    private Integer orderVersion;

    @Schema(description = "订单编号")
    private Long orderNumber;
}