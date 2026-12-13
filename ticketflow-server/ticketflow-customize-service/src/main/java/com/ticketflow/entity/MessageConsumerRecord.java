package com.ticketflow.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticketflow.data.BaseTableData;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.Date;

/**
 * 消息消费记录。可靠消息方案中的消费者消息记录，
 * 追踪消息的消费状态和处理结果，用于消息去重和幂等消费。
 * 数据表: d_message_consumer_record
 */
@EqualsAndHashCode(callSuper = true)
@Data
@TableName("d_message_consumer_record")
public class MessageConsumerRecord extends BaseTableData {


    private Long id;
    
    /**
     * 消息类型，详见MessageType枚举
     */
    private Integer messageType;
    
    
    /**
     * 消息的链路id
     */
    private Long messageTraceId;
    
    /**
     * 消息业务id
     */
    private Long messageBusinessesId;
    
    /**
     * 消息id
     */
    private Long messageId;
    
    /**
     * 消息topic
     */
    private String messageTopic;

    /**
     * 消息内容
     */
    private String messageContent;
    
    /**
     * 消息消费失败的异常信息
     */
    private String messageConsumerException;

    /**
     * 消息消费状态 1:未消费 -1:消费失败 2:消费成功
     */
    private Integer messageConsumerStatus;
    
    /**
     * 消息的消费次数
     */
    private Integer messageConsumerCount;
    
    /**
     * 消息对账状态，取值见 {@link com.ticketflow.enums.ReconciliationStatus}：1未对账 2无问题 3已处理 4有问题
     */
    private Integer reconciliationStatus;
    
    /**
     * 消息发送时间
     */
    private Date consumerTime;
}
