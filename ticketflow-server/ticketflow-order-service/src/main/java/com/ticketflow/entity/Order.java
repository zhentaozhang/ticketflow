package com.ticketflow.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticketflow.data.BaseTableData;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.util.Date;

/**
 * 订单实体。核心业务实体，记录用户购票订单的完整信息，关联购票人数据和节目场次。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("d_order")
public class Order extends BaseTableData implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private Long id;
    
    private Long orderNumber;
    
    private Long identifierId;

    private Long programId;
    
    private String programItemPicture;

    private Long userId;
    
    private String programTitle;
    
    private String programPlace;
    
    private Date programShowTime;
    
    /** 1:允许选座 0:不允许选座 */
    private Integer programPermitChooseSeat;

    private String distributionMode;

    private String takeTicketMode;

    private BigDecimal orderPrice;

    private Integer payOrderType;

    /** 1:未支付 2:已取消 3:已支付 4:已退单 */
    private Integer orderStatus;

    /**
     * 支付对账状态（取值见 {@link com.ticketflow.enums.ReconciliationStatus}）。
     * <p>
     * 和 {@link #reconciliationStatus} 分开：那个是“Redis 流水 ↔ DB 订单”的库存对账状态，
     * 这里是“渠道账单 ↔ DB 订单”的支付对账状态。两个流程关注的不是同一件事，
     * 共用一个字段会互相把对方标记成已完成。
     */
    private Integer payReconciliationStatus;
    
    /** 对账状态，取值见 {@link com.ticketflow.enums.ReconciliationStatus}：1未对账 2无问题 3已处理 4有问题 */
    private Integer reconciliationStatus;
    
    /**
     * 创建订单的接口版本，取值见 {@link com.ticketflow.enums.ProgramOrderVersion}：
     * 1=V1（同步锁座，历史链路，当前无策略实现）、2=V2（异步锁座 + Kafka 建单，唯一在跑的实现）。
     * 这个字段决定 {@code ProgramInventoryService} 走哪条座位收敛分支，不能随便写。
     */
    private Integer orderVersion;

    /**
     * 节目数据 outbox 状态：0 无需同步，1 待同步，2 已同步，3 死信。
     */
    private Integer programSyncStatus;

    /**
     * 生成订单时间
     */
    private Date createOrderTime;

    /**
     * 取消订单时间
     */
    private Date cancelOrderTime;

    /**
     * 支付订单时间
     */
    private Date payOrderTime;

    /**
     * 退款订单时间：渠道退款成功后本地置「已退单」的时刻，资金侧按它核对退款
     */
    private Date refundOrderTime;
}
