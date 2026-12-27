package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

/**
 * 暗池释放撮合请求（订单服务 → 节目服务）。
 */
@Data
public class DarkPoolReleaseDto {

    @Schema(description = "节目id")
    private Long programId;

    @Schema(description = "票档id")
    private Long ticketCategoryId;

    @Schema(description = "释放进入暗池的座位id列表")
    private List<Long> seatIds;
}
