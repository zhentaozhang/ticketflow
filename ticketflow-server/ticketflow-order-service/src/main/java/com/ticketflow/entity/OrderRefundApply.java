package com.ticketflow.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.ticketflow.data.BaseTableData;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.util.Date;

/**
 * 退票申请单（d_order_refund_apply）。
 * <p>
 * 与"订单被取消后渠道退款"不同：这是用户对已支付订单主动发起的退款，
 * 必须有独立的申请/审核/执行状态，才能回答"谁在什么时候申请、审核到哪一步、钱退了没有"。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("d_order_refund_apply")
public class OrderRefundApply extends BaseTableData implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.INPUT)
    private Long id;

    /**
     * 申请单号（对外展示、渠道退款幂等键的组成部分）。
     */
    private Long applyNo;

    private Long orderNumber;

    private Long userId;

    private Long programId;

    private BigDecimal refundAmount;

    /**
     * 1 待审核 2 退款中 3 已退款 4 已拒绝 5 退款失败
     */
    private Integer applyStatus;

    private String reason;

    private String auditRemark;

    private Date auditTime;

    private Date refundTime;

    /**
     * 下次允许确认渠道结果的时间。
     * <p>
     * 确认任务按 {@code (apply_status, next_confirm_time)} 取批，而不是按 {@code edit_time}：
     * 以前靠"确认一次就刷新 edit_time 把这条挪到队尾"来解决队头阻塞，代价是每次确认都要
     * 写一次这张表（在 16 张物理分片上，只带 apply_no 的 UPDATE 还会广播）。
     * 现在改成显式的退避游标：没结论就把它往后推，到期才再取。
     */
    private Date nextConfirmTime;
}
