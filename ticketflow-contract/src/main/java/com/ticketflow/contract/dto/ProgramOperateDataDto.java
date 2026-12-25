package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

/**
 * 节目数据操作 dto
 */
@Data
@Schema(description = "节目数据操作")
public class ProgramOperateDataDto {
    
    @Schema(description = "节目id")
    @NotNull
    private Long programId;
    
    @Schema(requiredMode = RequiredMode.REQUIRED)
    @NotNull
    private List<TicketCategoryCountDto> ticketCategoryCountDtoList;
    
    @Schema(description = "座位id集合")
    @NotNull
    private List<Long> seatIdList;
    
    @Schema(description = "座位状态")
    @NotNull
    private Integer sellStatus;
    
    @Schema(description = "创建订单时的版本")
    @NotNull
    private Integer orderVersion;

    @Schema(description = "订单编号")
    private Long orderNumber;

    /**
     * 触发本次节目数据变更的订单操作状态：PAY / CANCEL / REFUND。
     * <p>
     * 调用方必须显式传递，避免节目服务仅凭座位当前状态猜测“取消”还是“退款”。
     * 旧客户端/旧 outbox 可能不带该字段，节目服务保留按历史数据推断的兜底。
     */
    @Schema(description = "订单操作状态：PAY/CANCEL/REFUND")
    private Integer operateStatus;
}
