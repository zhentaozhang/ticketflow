package com.ticketflow.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticketflow.data.BaseTableData;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;

/**
 * 购票人订单操作记录。记录订单中每个购票人的余票扣减/恢复操作，
 * 用于高并发场景下对余票变更的审计和回滚。
 * 数据表: d_order_ticket_user_record
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("d_order_ticket_user_record")
public class OrderTicketUserRecord extends BaseTableData implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 主键id
     */
    private Long id;
    
    /**
     * 订单编号
     * */
    private Long orderNumber;

    /**
     * 记录id
     */
    private Long identifierId;
    
    /**
     * 购票人订单id
     * */
    private Long ticketUserOrderId;

    /**
     * 节目表id
     */
    private Long programId;

    /**
     * 用户id
     */
    private Long userId;

    /**
     * 购票人id
     */
    private Long ticketUserId;

    /**
     * 座位id
     */
    private Long seatId;
    
    /**
     * 座位信息
     * */
    private String seatInfo;
    
    /**
     * 节目票档id
     * */
    private Long ticketCategoryId;

    /**
     * 订单价格
     */
    private BigDecimal orderPrice;

    /**
     * 记录类型编码，取值见 {@link com.ticketflow.enums.RecordType}：1扣减余票 2改变状态 3增加余票。
     * <p>
     * <b>这是记录类型的唯一存储</b>。以前还有一列 {@code record_type_value}（reduce/changeStatus/increase）
     * 存同一个概念的字符串形式，两列各由调用方手写——加一种类型时漏改一处就会让它们指向不同语义，
     * 而且不会编译失败。现在字符串只在使用点由 {@code RecordType.getValueByCode(code)} 派生。
     */
    private Integer recordTypeCode;
    


    /**
     * 对账状态，取值见 {@link com.ticketflow.enums.ReconciliationStatus}：1未对账 2无问题 3已处理 4有问题
     */
    private Integer reconciliationStatus;
    
    /**
     * 创建类型 1:正常创建 2:补偿创建
     * */
    private Integer createType;
}
