package com.ticketflow.dto;

import lombok.Data;

import java.util.List;

/**
 * 座位位图同步请求（订单服务 → 节目服务）：把主链路座位状态迁移同步到 Bitset 位图。
 */
@Data
public class SeatBitsetSyncDto {

    private Long programId;

    private Long ticketCategoryId;

    private List<Long> seatIds;

    /** 目标售卖状态：1=NO_SOLD 2=LOCK 3=SOLD */
    private Integer targetSellStatus;

    private Long orderNumber;
}
