package com.ticketflow.program.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 座位位图快照（供前端轻量选座渲染）。
 */
@Data
public class SeatBitmapVo {

    @Schema(description = "节目id")
    private Long programId;

    @Schema(description = "票档id")
    private Long ticketCategoryId;

    @Schema(description = "座位总数（位图有效位数）")
    private Integer totalSeats;

    @Schema(description = "座位图版本号（状态变更即自增，可用于增量刷新）")
    private String version;

    @Schema(description = "座位拓扑描述符：totalSeats|segStart:segLen,...")
    private String topology;

    @Schema(description = "可售座位位图（Base64，Big-Endian 位序，bit=1 可售）")
    private String availBitmap;

    @Schema(description = "已售座位位图（Base64，Big-Endian 位序，bit=1 已售）")
    private String soldBitmap;
}
