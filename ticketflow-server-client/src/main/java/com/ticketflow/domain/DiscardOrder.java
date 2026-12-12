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

    /**
     * 入队时间（毫秒时间戳）。
     * <p>
     * 存在的目的只有一个：让对账任务能算出"最老这条等了多久"。
     * 只有积压**条数**看不出危险——积压 1 条但等了 3 天，比积压 50 条刚入队严重得多，
     * 因为前者说明这条永远处理不掉。
     * <p>
     * 用 {@code Long} 而非 {@code long}：兼容历史上没有该字段的 JSON（旧记录反序列化后为 null，
     * 采样时按"取不到"处理，不写假的 0）。
     */
    private Long createdAt;
    
    public DiscardOrder(OrderCreateMq orderCreateMq, Integer discardOrderReason) {
        this.orderCreateMq = orderCreateMq;
        this.discardOrderReason = discardOrderReason;
        this.createdAt = System.currentTimeMillis();
    }
    
    public DiscardOrder(OrderCreateMq orderCreateMq, Integer discardOrderReason, String errorMsg) {
        this(orderCreateMq, discardOrderReason);
        this.errorMsg = errorMsg;
    }

    public DiscardOrder(OrderCreateMq orderCreateMq, Integer discardOrderReason, String errorMsg,
                        boolean resourceReleased) {
        this(orderCreateMq, discardOrderReason, errorMsg);
        this.resourceReleased = resourceReleased;
    }
}
