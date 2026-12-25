package com.ticketflow.order.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.ticketflow.data.BaseTableData;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.io.Serial;
import java.io.Serializable;
import java.util.Date;

/**
 * 电子票（d_ticket）。支付成功后按购票人/座位出票，核销时按票面签名验真。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("d_ticket")
public class Ticket extends BaseTableData implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.INPUT)
    private Long id;

    /**
     * 票号（对外展示与核销定位）。
     */
    private Long ticketNo;

    private Long orderNumber;

    private Long userId;

    private Long programId;

    private Long ticketUserId;

    private Long seatId;

    private Long ticketCategoryId;

    private String seatInfo;

    /**
     * 票面二维码内容：base64url(keyId|ticketNo|orderNumber|hmac)。
     */
    private String qrCode;

    /**
     * 1 未核销 2 已核销 3 已作废
     */
    private Integer verifyStatus;

    private Date verifyTime;

    private String verifyBy;
}
