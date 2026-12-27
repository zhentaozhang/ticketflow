package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 未支付订单延迟取消消息（节目服务投递 Redisson 延迟队列，订单服务消费）。
 */
@Data
public class DelayOrderCancelMessageDto {

    @Schema(description = "消息链路追踪id")
    private Long messageTraceId;

    @Schema(description = "消息id")
    private Long messageId;

    @Schema(description = "节目id")
    private Long programId;

    @Schema(description = "订单号")
    private Long orderNumber;
}
