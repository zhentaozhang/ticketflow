package com.ticketflow.contract.dto;

import lombok.Data;

import java.util.List;

/**
 * 暗池撮合后建单失败/候补无效时，回滚预生成订单号对座位归属的占用。
 */
@Data
public class DarkPoolRollbackDto {

    private Long programId;

    private Long ticketCategoryId;

    private Long orderNumber;

    private List<Long> seatIds;
}
