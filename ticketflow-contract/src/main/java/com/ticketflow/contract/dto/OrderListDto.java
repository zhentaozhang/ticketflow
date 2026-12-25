package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 订单列表查询 dto
 */
@Data
@Schema(description = "订单列表查询")
public class OrderListDto {
    
    @Schema(description = "用户id")
    @NotNull
    private Long userId;

    @Schema(description = "页码，从 1 开始，默认 1")
    private Integer page;

    @Schema(description = "每页条数，默认 20，最大 50")
    private Integer size;

}