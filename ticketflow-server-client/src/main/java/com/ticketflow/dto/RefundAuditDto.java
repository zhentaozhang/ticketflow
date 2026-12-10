package com.ticketflow.dto;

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

    @Schema(description = "true 通过，false 拒绝")
    @NotNull
    private Boolean approved;

    @Schema(description = "审核备注")
    @Size(max = 256)
    private String remark;
}
