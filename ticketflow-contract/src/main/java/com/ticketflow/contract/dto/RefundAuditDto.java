package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 退票审核（管理端内部调用）。
 */
@Data
@Schema(description = "退票审核")
public class RefundAuditDto implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "申请单号")
    @NotNull
    private Long applyNo;

    /**
     * 订单号（分片键）。
     * <p>
     * {@code d_order_refund_apply} 的分片键是 {@code order_number}，只带 {@code apply_no}
     * 的查询会被广播到 16 张物理表再各取一条。审核是管理端动作，调用方本来就知道是哪一单，
     * 没有理由让它只能按申请单号单键查。
     */
    @Schema(description = "订单号（分片键）")
    @NotNull
    private Long orderNumber;

    @Schema(description = "true 通过，false 拒绝")
    @NotNull
    private Boolean approved;

    @Schema(description = "审核备注")
    @Size(max = 256)
    private String remark;
}
