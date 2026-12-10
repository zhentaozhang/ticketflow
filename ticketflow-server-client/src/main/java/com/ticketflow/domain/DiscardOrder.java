package com.ticketflow.domain;

import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 废弃订单。在订单创建过程中因异常（MQ延迟、余票不足等）需要丢弃的订单信息。
 */
@Data
@NoArgsConstructor
public class DiscardOrder {
    /**
     * 参数信息
     * */
    private OrderCreateMq orderCreateMq;
    
    /**
     * 原因
     * */
    private Integer discardOrderReason;
    
    /**
     * 错误信息
     * */
    private String errorMsg;

    /**
     * 资源是否已经在写入这条记录之前完成回滚。
     * <p>
     * 消费者因消息超时主动丢弃时，会先完成一次释放，再写这条记录用于观测；
     * 定时补偿看到 true 时只删除记录，不再重复释放，避免把已经卖给新订单的座位再次放回可售池。
     */
    private boolean resourceReleased;
    
    public DiscardOrder(OrderCreateMq orderCreateMq, Integer discardOrderReason) {
        this.orderCreateMq = orderCreateMq;
        this.discardOrderReason = discardOrderReason;
    }
    
    public DiscardOrder(OrderCreateMq orderCreateMq, Integer discardOrderReason, String errorMsg) {
        this.orderCreateMq = orderCreateMq;
        this.discardOrderReason = discardOrderReason;
        this.errorMsg = errorMsg;
    }

    public DiscardOrder(OrderCreateMq orderCreateMq, Integer discardOrderReason, String errorMsg,
                        boolean resourceReleased) {
        this(orderCreateMq, discardOrderReason, errorMsg);
        this.resourceReleased = resourceReleased;
    }
}
