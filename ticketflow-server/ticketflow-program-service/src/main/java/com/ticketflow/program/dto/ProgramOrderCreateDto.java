package com.ticketflow.program.dto;

import com.ticketflow.contract.dto.SeatDto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

/**
 * 节目订单创建 dto
 */
@Data
@Schema(description = "节目订单创建")
public class ProgramOrderCreateDto {
    
    @Schema(description = "节目id")
    @NotNull
    private Long programId;
    
    @Schema(description = "用户id（由网关按登录态注入，请求体中的值会被忽略）")
    private Long userId;
    
    @Schema(description = "购票人id集合")
    @NotNull
    private List<Long> ticketUserIdList;
    
    @Schema(description = "座位")
    private List<SeatDto> seatDtoList;
    
    @Schema(description = "节目票档id(如果不选座位，那么票档id必填)")
    private Long ticketCategoryId;
    
    @Schema(description = "购买票数量(如果不选座位，那么购买票数量必填)")
    private Integer ticketCount;

    /**
     * 客户端生成的请求标识（建议 UUID），用于下单幂等。
     * <p>
     * 同一次「下单意图」的所有重试（双击、超时重发、网关重试）必须带同一个 requestId：
     * 服务端据此返回**同一个订单号**，而不是再建一张订单。
     * 为空时退化为无幂等，行为与改动前一致。
     */
    @Schema(description = "客户端幂等键（一次下单意图一个，重试复用）")
    private String requestId;
}
