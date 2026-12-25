package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 用户发起退票申请。
 */
@Data
@Schema(description = "退票申请")
public class RefundApplyDto implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "订单号")
    @NotNull
    private Long orderNumber;

    @Schema(description = "退款原因")
    @Size(max = 256)
    private String reason;
}
