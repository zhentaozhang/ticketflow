package com.ticketflow.order.vo;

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

    @Schema(description = "退款申请号")
    private Long applyNo;

    @Schema(description = "订单号")
    private Long orderNumber;

    @Schema(description = "节目id")
    private Long programId;

    @Schema(description = "申请退款金额")
    private BigDecimal refundAmount;

    @Schema(description = "1 待审核 2 退款中 3 已退款 4 已拒绝 5 退款失败")
    private Integer applyStatus;

    @Schema(description = "退款原因")
    private String reason;

    @Schema(description = "审核备注")
    private String auditRemark;

    @Schema(description = "审核时间")
    private Date auditTime;

    @Schema(description = "退款到账时间")
    private Date refundTime;

    @Schema(description = "申请创建时间")
    private Date createTime;
}
