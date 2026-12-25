package com.ticketflow.contract.domain;

import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 发送超时待确认订单。
 * 请求侧 Kafka 发送确认超时降级为"已受理"时写入 Redis PENDING 队列，
 * 由 order-service 对账任务扫描：订单已建则移除，未建则回滚 Redis 座位。
 */
@Data
@NoArgsConstructor
public class PendingOrder {
    /**
     * 参数信息
     */
    private OrderCreateMq orderCreateMq;

    /**
     * 入队时间（毫秒时间戳），用于采样"最老待确认订单等了多久"。
     * 见 {@link DiscardOrder#getCreatedAt()} 的说明。
     */
    private Long createdAt;

    public PendingOrder(OrderCreateMq orderCreateMq) {
        this.orderCreateMq = orderCreateMq;
        this.createdAt = System.currentTimeMillis();
    }
}
