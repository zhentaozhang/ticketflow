package com.ticketflow.order.messaging.inbound.kafka;

import com.alibaba.fastjson.JSON;
import com.ticketflow.contract.domain.OrderCreateMq;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.order.service.order.BatchCreateService;
import com.ticketflow.order.service.order.OrderService;
import com.ticketflow.order.messaging.backpressure.BackpressureController;
import com.ticketflow.order.domain.BatchCreateResult;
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
import java.util.Map;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static com.ticketflow.constant.Constant.SPRING_INJECT_PREFIX_DISTINCTION_NAME;

/**
 * Kafka 异步订单创建消费者（批量监听）。
 * <p>
 * 一批记录解析后交给 {@link BatchCreateService} 按分片微批落库；
 * 延迟超过阈值只打告警，消息继续落库，不静默丢单。
 */
@Slf4j
@NoArgsConstructor
@Component
public class CreateOrderConsumer {

    @Autowired
    private OrderService orderService;

    @Autowired
    private BatchCreateService orderBatchCreateService;

    @Autowired
    private DiscardRecorder discardRecorder;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired(required = false)
    private BackpressureController backpressureController;

    public CreateOrderConsumer(OrderService orderService,
                               BatchCreateService orderBatchCreateService,
                               DiscardRecorder discardRecorder,
                               MeterRegistry meterRegistry) {
        this(orderService, orderBatchCreateService, discardRecorder, meterRegistry, null);
    }

    public CreateOrderConsumer(OrderService orderService,
                               BatchCreateService orderBatchCreateService,
                               DiscardRecorder discardRecorder,
                               MeterRegistry meterRegistry,
                               BackpressureController backpressureController) {
        this.orderService = orderService;
        this.orderBatchCreateService = orderBatchCreateService;
        this.discardRecorder = discardRecorder;
        this.meterRegistry = meterRegistry;
        this.backpressureController = backpressureController;
    }

    /**
     * 延迟告警阈值：消息从下单到被处理超过这个时长只打告警并继续落库，不丢单。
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
            OrderCreateMq orderCreateMq;
            try {
                orderCreateMq = JSON.parseObject(value, OrderCreateMq.class);
            } catch (Exception e) {
                // 单条非法 JSON 跳过并计数，避免毒消息拖垮整批正常订单的重试/丢弃
                log.error("创建订单消息解析失败，跳过 value : {}", value, e);
                if (meterRegistry != null) {
                    BusinessMetrics.increment(meterRegistry, Metrics.ORDER_CREATE_FAIL_TOTAL,
                            Metrics.REASON, "malformed_message");
                }
                continue;
            }
            if (orderCreateMq == null || orderCreateMq.getOrderNumber() == null) {
                log.error("创建订单消息缺少订单号，跳过 value : {}", value);
                continue;
            }
            // 优先用 Kafka 记录时间，缺失时回退到消息内下单时间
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
                // 已受理订单全部正常落库；延迟超过阈值只打告警，不再静默丢单
                log.warn("消费到kafka的创建订单消息延迟超过告警阈值 {} 毫秒，继续落库 订单号 : {}",
                        messageDelayTimeMs, orderCreateMq.getOrderNumber());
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


}
