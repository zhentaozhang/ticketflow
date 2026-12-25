package com.ticketflow.contract.vo;

import lombok.Data;

/**
 * 座位位图快照（供前端轻量选座渲染）。
 */
@Data
public class SeatBitmapVo {

    private Long programId;

    private Long ticketCategoryId;

    private Integer totalSeats;

    private String version;

    private String topology;

    private String availBitmap;

    private String soldBitmap;
}
