package com.ticketflow.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 订单创建 dto（同步 Feign 入口）。
 */
@Schema(description = "订单创建")
public class OrderCreateDto extends OrderCreateCommand {
}
