package com.ticketflow.contract.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.util.Date;

/**
 * 退票申请单视图。
 */
@Data
@Schema(description = "退票申请单")
public class RefundApplyVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private Long applyNo;

    private Long orderNumber;

    private Long programId;

    private BigDecimal refundAmount;

    @Schema(description = "1 待审核 2 退款中 3 已退款 4 已拒绝 5 退款失败")
    private Integer applyStatus;

    private String reason;

    private String auditRemark;

    private Date auditTime;

    private Date refundTime;

    private Date createTime;
}
