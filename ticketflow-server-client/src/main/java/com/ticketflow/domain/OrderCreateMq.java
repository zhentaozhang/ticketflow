package com.ticketflow.domain;

import com.ticketflow.dto.OrderCreateCommand;

/**
 * 订单创建 mq 需要的数据（异步 Kafka 入口）。
 */
public class OrderCreateMq extends OrderCreateCommand {
}
