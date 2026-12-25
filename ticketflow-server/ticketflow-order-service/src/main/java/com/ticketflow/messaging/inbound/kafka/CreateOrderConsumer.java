package com.ticketflow.messaging.inbound.kafka;

import com.alibaba.fastjson.JSON;
import com.ticketflow.domain.OrderCreateMq;
import com.ticketflow.dto.OrderTicketUserCreateDto;
import com.ticketflow.enums.DiscardOrderReason;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.service.OrderBatchCreateService;
import com.ticketflow.service.OrderService;
import com.ticketflow.messaging.backpressure.OrderConsumerBackpressureController;
import com.ticketflow.service.domain.BatchCreateResult;
import com.ticketflow.util.StringUtil;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static com.ticketflow.constant.Constant.SPRING_INJECT_PREFIX_DISTINCTION_NAME;

/**
 * Kafka 异步订单创建消费者（批量监听）。
 * <p>
 * 一批记录解析后交给 {@link OrderBatchCreateService} 按分片微批落库；
 * 延迟超过丢弃闸的消息仍按原逻辑回滚 Redis 座位并写 DISCARD_ORDER 留痕。
 */
@Slf4j
@NoArgsConstructor
@Component
public class CreateOrderConsumer {

    @Autowired
    private OrderService orderService;

    @Autowired
    private OrderBatchCreateService orderBatchCreateService;

    @Autowired
    private CreateOrderDiscardRecorder discardRecorder;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired(required = false)
    private OrderConsumerBackpressureController backpressureController;

    public CreateOrderConsumer(OrderService orderService,
                               OrderBatchCreateService orderBatchCreateService,
                               CreateOrderDiscardRecorder discardRecorder,
                               MeterRegistry meterRegistry) {
        this(orderService, orderBatchCreateService, discardRecorder, meterRegistry, null);
    }

    public CreateOrderConsumer(OrderService orderService,
                               OrderBatchCreateService orderBatchCreateService,
                               CreateOrderDiscardRecorder discardRecorder,
                               MeterRegistry meterRegistry,
                               OrderConsumerBackpressureController backpressureController) {
        this.orderService = orderService;
        this.orderBatchCreateService = orderBatchCreateService;
        this.discardRecorder = discardRecorder;
        this.meterRegistry = meterRegistry;
        this.backpressureController = backpressureController;
    }

    /**
     * 丢弃闸：消息从下单到被处理超过这个时长就直接丢弃（那时用户已经不等了）。
     */
    static final long MESSAGE_DELAY_TIME = 20000L;

    @Value("${ticketflow.order.message-delay-time-ms:" + MESSAGE_DELAY_TIME + "}")
    private long messageDelayTimeMs = MESSAGE_DELAY_TIME;

    /**
     * 批量消费入口：一批记录处理成功后才提交 offset（至少一次语义）。
     */
    @KafkaListener(id = "${spring.kafka.consumer.listener-id:createOrderKafkaListener}",
            topics = {SPRING_INJECT_PREFIX_DISTINCTION_NAME + "-" + "${spring.kafka.topic:create_order}"},
            concurrency = "${spring.kafka.consumer.concurrency:48}")
    public void consumerOrderMessages(List<ConsumerRecord<String, String>> consumerRecords) {
        if (consumerRecords == null || consumerRecords.isEmpty()) {
            return;
        }
        List<OrderCreateMq> validMessages = new ArrayList<>(consumerRecords.size());
        Map<Long, String> versionTags = new HashMap<>();
        long now = System.currentTimeMillis();
        for (ConsumerRecord<String, String> consumerRecord : consumerRecords) {
            String value = consumerRecord.value();
            if (StringUtil.isEmpty(value)) {
                continue;
            }
            OrderCreateMq orderCreateMq = JSON.parseObject(value, OrderCreateMq.class);
            long recordTimestamp = (consumerRecord.timestamp() > 0)
                    ? consumerRecord.timestamp()
                    : (orderCreateMq.getCreateOrderTime() != null
                    ? orderCreateMq.getCreateOrderTime().getTime() : now);
            long delayTime = Math.max(0L, now - recordTimestamp);
            log.debug("消费到kafka的创建订单消息 订单号 : {} 延迟时间 : {} 毫秒",
                    orderCreateMq.getOrderNumber(), delayTime);
            if (log.isDebugEnabled()) {
                log.debug("消费到kafka的创建订单消息 消息体 : {}", value);
            }
            String versionTag = Objects.toString(orderCreateMq.getOrderVersion(), Metrics.RESULT_UNKNOWN);
            BusinessMetrics.recordSeconds(meterRegistry, Metrics.ORDER_CREATE_DELAY_SECONDS,
                    delayTime / 1000.0d, Metrics.VERSION, versionTag);
            if (delayTime > messageDelayTimeMs) {
                discardExpiredMessage(orderCreateMq, delayTime);
                continue;
            }
            versionTags.put(orderCreateMq.getOrderNumber(), versionTag);
            validMessages.add(orderCreateMq);
        }
        if (validMessages.isEmpty()) {
            return;
        }
        if (backpressureController != null) {
            backpressureController.acquirePermission();
        }
        BatchCreateResult result = orderBatchCreateService.createBatch(validMessages);
        Set<Long> created = new HashSet<>(result.getCreatedOrderNumbers());
        for (Map.Entry<Long, String> entry : versionTags.entrySet()) {
            if (created.contains(entry.getKey())) {
                BusinessMetrics.increment(meterRegistry, Metrics.ORDER_CREATED_TOTAL,
                        Metrics.VERSION, entry.getValue());
            }
        }
        log.info("消费到kafka的创建订单消息 批量建单完成 新建 : {} 幂等重复 : {}",
                result.createdCount(), result.getDuplicateOrderNumbers().size());
    }

    private void discardExpiredMessage(OrderCreateMq orderCreateMq, long delayTime) {
        Map<Long, List<OrderTicketUserCreateDto>> orderTicketUserSeatList =
                orderCreateMq.getOrderTicketUserCreateDtoList().stream()
                        .collect(Collectors.groupingBy(OrderTicketUserCreateDto::getTicketCategoryId));
        Map<Long, List<Long>> seatMap = new HashMap<>(orderTicketUserSeatList.size());
        orderTicketUserSeatList.forEach((k, v) -> {
            seatMap.put(k, v.stream().map(OrderTicketUserCreateDto::getSeatId).collect(Collectors.toList()));
        });
        log.info("消费到kafka的创建订单消息延迟时间大于了 {} 毫秒 此订单消息被丢弃 订单号 : {} 座位信息 : {}",
                delayTime, orderCreateMq.getOrderNumber(), JSON.toJSONString(seatMap));
        boolean released = false;
        try {
            released = orderService.rollbackProgramSeatByDiscard(orderCreateMq);
        } catch (Exception rollbackException) {
            log.error("丢弃订单回滚Redis座位失败 订单号 : {}", orderCreateMq.getOrderNumber(), rollbackException);
        }
        orderService.removePendingOrder(orderCreateMq);
        boolean durable = discardRecorder.record(orderCreateMq, DiscardOrderReason.CONSUMER_DELAY,
                "消费延迟", released);
        if (!durable) {
            log.error("丢弃订单留痕彻底失败，接受该条消息丢失并提交 offset 订单号 : {}",
                    orderCreateMq.getOrderNumber());
        }
    }
}
