package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

/**
 * 暗池撮合后建单失败/候补无效时，回滚预生成订单号对座位归属的占用。
 */
@Data
public class DarkPoolRollbackDto {

    @Schema(description = "节目id")
    private Long programId;

    @Schema(description = "票档id")
    private Long ticketCategoryId;

    @Schema(description = "暗池撮合预生成的订单号")
    private Long orderNumber;

    @Schema(description = "需回滚归属的座位id列表")
    private List<Long> seatIds;
}
