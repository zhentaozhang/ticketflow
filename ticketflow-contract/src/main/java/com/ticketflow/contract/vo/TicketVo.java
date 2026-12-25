package com.ticketflow.contract.vo;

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

    private Long ticketNo;

    private Long orderNumber;

    private Long programId;

    private String seatInfo;

    private String qrCode;

    @Schema(description = "1 未核销 2 已核销 3 已作废")
    private Integer verifyStatus;

    private Date verifyTime;

    private String verifyBy;
}
