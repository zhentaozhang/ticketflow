package com.ticketflow.order.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.util.Date;

/**
 * 电子票视图。
 */
@Data
@Schema(description = "电子票")
public class TicketVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "票号")
    private Long ticketNo;

    @Schema(description = "订单号")
    private Long orderNumber;

    @Schema(description = "节目id")
    private Long programId;

    @Schema(description = "座位信息（如 1排1座）")
    private String seatInfo;

    @Schema(description = "票面二维码内容（含票面 HMAC 签名）")
    private String qrCode;

    @Schema(description = "1 未核销 2 已核销 3 已作废")
    private Integer verifyStatus;

    @Schema(description = "核销时间")
    private Date verifyTime;

    @Schema(description = "核销渠道/操作人")
    private String verifyBy;
}
