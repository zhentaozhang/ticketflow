package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 订单存在性查询入参（服务间内部接口）。
 * <p>
 * 供 program-service 的孤儿锁座回收使用：它只关心「这笔 Lua 流水对应的订单到底建没建成」，
 * 不需要订单内容，所以只传两个分片键，避免把整张订单读出来。
 */
@Data
@Schema(description = "订单存在性查询")
public class OrderExistsDto {

    @Schema(description = "用户id（分片键之一，可走 user_id 索引）")
    @NotNull
    private Long userId;

    @Schema(description = "订单编号（分片键之一）")
    @NotNull
    private Long orderNumber;
}
