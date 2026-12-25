package com.ticketflow.contract.dto;

import lombok.Data;

import java.util.List;

/**
 * 暗池释放撮合请求（订单服务 → 节目服务）。
 */
@Data
public class DarkPoolReleaseDto {

    private Long programId;

    private Long ticketCategoryId;

    private List<Long> seatIds;
}
