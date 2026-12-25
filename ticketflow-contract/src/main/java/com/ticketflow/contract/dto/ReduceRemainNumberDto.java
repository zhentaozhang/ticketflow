package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

/**
 * 扣减余票相关操作 dto
 */
@Data
@Schema(description = "扣减余票相关操作")
public class ReduceRemainNumberDto {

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

    @Schema(description = "订单号（用于幂等重试溯源）")
    private Long orderNumber;
}