package com.ticketflow.order.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.util.Date;

/**
 * 候补订单实体（d_waitlist_order_0..7，基因分片）。
 */
@Data
@TableName("d_waitlist_order")
public class WaitlistOrder {

    @TableId(value = "id", type = IdType.INPUT)
    private Long id;

    private Long waitlistNo;

    private Long userId;

    private Long programId;

    private Long ticketCategoryId;

    private Integer ticketCount;

    private Integer requireContiguous;

    private String ticketUserIds;

    private BigDecimal totalAmount;

    /** 1=候补中 2=已兑现 3=已过期退回 4=主动取消 */
    private Integer waitlistStatus;

    private Long fulfilledOrderNumber;

    private Date expireTime;

    private Date createTime;

    private Date editTime;
}
