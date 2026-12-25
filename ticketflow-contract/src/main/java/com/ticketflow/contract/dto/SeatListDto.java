package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

/**
 * 节目座位列表 dto
 */
@Data
@Schema(description = "节目座位列表")
public class SeatListDto {
    
    @Schema(description = "节目表id")
    @NotNull
    private Long programId;

    /**
     * 需要拉取的排号。为空时返回整场座位（兼容旧客户端）；
     * 传入后只返回这些排，把「整场 HVALS」降成「可视区域 HVALS」。
     */
    @Schema(description = "需要拉取的排号；为空返回整场")
    private List<Integer> rowCodes;

    /**
     * 客户端上次拿到的座位图版本。与当前版本一致时服务端直接回 304，不返回座位体。
     */
    @Schema(description = "客户端上次拿到的座位图版本（ETag）")
    private String seatVersion;
}
