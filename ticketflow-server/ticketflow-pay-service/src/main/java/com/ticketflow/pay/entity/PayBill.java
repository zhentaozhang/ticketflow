package com.ticketflow.pay.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticketflow.data.BaseTableData;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.util.Date;

/**
 * 支付账单。记录每笔支付的流水信息，包括支付渠道、金额、状态和时间。
 * 与订单系统解耦，支持多种支付渠道(支付宝等)。
 * 数据表: d_pay_bill
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("d_pay_bill")
public class PayBill extends BaseTableData implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 主键id
     */
    private Long id;

    /**
     * 支付流水号
     */
    private String payNumber;

    /**
     * 商户订单号
     */
    private String outOrderNo;

    /**
     * 支付渠道
     */
    private String payChannel;

    /**
     * 支付环境
     */
    private String payScene;

    /**
     * 订单标题
     */
    private String subject;

    /**
     * 三方交易凭证号
     */
    private String tradeNumber;

    /**
     * 支付金额
     */
    private BigDecimal payAmount;

    /**
     * 支付种类
     *
     */
    private Integer payBillType;

    /**
     * 支付状态
     */
    private Integer payBillStatus;

    /**
     * 最近一次发起支付的时间。用户可能反复拉起支付，所以它只用于主动查单的候选排序。
     */
    private Date payRequestTime;

    /**
     * 支付完成时间。只在渠道确认收款后写入。
     */
    private Date payTime;

    /**
     * 渠道侧关单时间。与 payTime 分开，避免「支付完成时间」和「交易关闭时间」共用一个字段。
     */
    private Date closeTime;
}
