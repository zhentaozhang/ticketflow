package com.ticketflow.order.messaging.inbound.kafka;

import com.alibaba.fastjson.JSON;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.core.SpringUtil;
import com.ticketflow.contract.domain.DiscardOrder;
import com.ticketflow.contract.domain.OrderCreateMq;
import com.ticketflow.enums.DiscardOrderReason;
import com.ticketflow.observability.Metrics;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;
import java.util.Objects;

/**
 * 建单消息"丢弃留痕"的统一入口。
 * <p>
 * 两个调用方：
 * <ul>
 *   <li>消费者自己：消息延迟超过阈值（用户已经不等了）时主动丢弃；</li>
 *   <li>Kafka 容器的错误处理器：可重试异常在退避重试穷尽之后由这里落库留痕。</li>
 * </ul>
 * 留痕之后，资源回滚（座位退回未售、余票恢复）与状态收敛交给对账任务
 * {@code OrderReconciliationService#discardOrderCompensation}，本类只负责"记这一笔被丢了"。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DiscardRecorder implements ConsumerRecordRecoverer {

    private final RedisCache redisCache;

    private final MeterRegistry meterRegistry;

    private final KafkaTemplate<String, String> kafkaTemplate;

    @Value("${ticketflow.kafka.discard-dlq-topic:create_order_dlq}")
    private String discardDlqTopic;

    /**
     * 写入丢弃记录 + 上报指标。
     * 记录里带完整的建单消息，对账任务据此做幂等回滚。
     */
    public boolean record(OrderCreateMq orderCreateMq, DiscardOrderReason reason, String errorMsg) {
        return record(orderCreateMq, reason, errorMsg, false);
    }

    /**
     * 写入丢弃记录 + 上报指标（可指定资源是否已提前释放）。
     *
     * @param orderCreateMq    被丢弃的建单消息
     * @param reason           丢弃原因
     * @param errorMsg         错误信息
     * @param resourceReleased 写记录前是否已释放过座位资源（对账时不再重复释放）
     * @return true 表示 Redis 或 Kafka 至少一侧写入成功
     */
    public boolean record(OrderCreateMq orderCreateMq, DiscardOrderReason reason, String errorMsg,
                          boolean resourceReleased) {
        RedisKeyBuild key = RedisKeyBuild.createRedisKey(RedisKeyManage.DISCARD_ORDER, orderCreateMq.getProgramId());
        DiscardOrder discardOrder = new DiscardOrder(orderCreateMq, reason.getCode(), errorMsg, resourceReleased);
        boolean redisWritten = false;
        boolean kafkaWritten = false;
        try {
            redisCache.rightPushForList(key, discardOrder);
            redisCache.expire(key, 7, TimeUnit.DAYS);
            redisWritten = true;
        } catch (Exception e) {
            log.error("写入 DISCARD_ORDER Redis 失败，转 Kafka 丢弃死信 orderNumber : {}",
                    orderCreateMq.getOrderNumber(), e);
        }
        if (redisWritten) {
            // Redis 已留痕：DLQ 只是副本，异步发，不能在这里同步等待——
            // 批量丢弃时每条消息阻塞消费线程，48 个并发消费线程会被全部拖住，
            // 反而让积压进一步恶化。发失败只记指标，不改变"已留痕"这个事实。
            sendDlqAsync(orderCreateMq, discardOrder);
            kafkaWritten = true;
        } else {
            // Redis 写失败：DLQ 是唯一的留痕出口，必须同步确认。
            // 这里的 3 秒等待是保底代价——只有在 Redis 不可用时才付。
            kafkaWritten = sendDlqBlocking(orderCreateMq, discardOrder);
        }
        boolean durable = redisWritten || kafkaWritten;
        if (!durable) {
            meterRegistry.counter(Metrics.ORDER_DISCARD_PERSIST_FAIL_TOTAL).increment();
        }
        markProgramReconciliationDirty(orderCreateMq.getProgramId());
        // 只保留 reason 标签：programId 无界，作为 Prometheus 标签会导致时间线爆炸。
        // 需要按节目定位丢弃原因时，从 DISCARD_ORDER 记录里取（key 已带 programId）。
        meterRegistry.counter(Metrics.ORDER_CREATE_FAIL_TOTAL,
                        Metrics.REASON, reasonMetric(reason))
                .increment();
        return durable;
    }

    /**
     * 异步发 DLQ 副本。Redis 已经留痕，这里失败不影响正确性。
     */
    private void sendDlqAsync(OrderCreateMq orderCreateMq, DiscardOrder discardOrder) {
        try {
            kafkaTemplate.send(SpringUtil.getPrefixDistinctionName() + "-" + discardDlqTopic,
                    String.valueOf(orderCreateMq.getOrderNumber()), JSON.toJSONString(discardOrder))
                    .whenComplete((result, ex) -> {
                        if (ex != null) {
                            log.warn("DISCARD_ORDER Kafka DLQ 异步写入失败，Redis 已留痕 orderNumber : {}",
                                    orderCreateMq.getOrderNumber(), ex);
                        }
                    });
        } catch (Exception e) {
            log.warn("DISCARD_ORDER Kafka DLQ 提交失败，Redis 已留痕 orderNumber : {}",
                    orderCreateMq.getOrderNumber(), e);
        }
    }

    /**
     * 同步发 DLQ：Redis 写失败时它是唯一留痕出口，必须等到确认。
     *
     * @return 是否写入成功
     */
    private boolean sendDlqBlocking(OrderCreateMq orderCreateMq, DiscardOrder discardOrder) {
        try {
            kafkaTemplate.send(SpringUtil.getPrefixDistinctionName() + "-" + discardDlqTopic,
                            String.valueOf(orderCreateMq.getOrderNumber()), JSON.toJSONString(discardOrder))
                    .get(3, TimeUnit.SECONDS);
            return true;
        } catch (Exception e) {
            log.error("DISCARD_ORDER Redis 与 Kafka DLQ 均写入失败，消息可能丢失 orderNumber : {}",
                    orderCreateMq.getOrderNumber(), e);
            return false;
        }
    }

    private void markProgramReconciliationDirty(Long programId) {
        if (programId == null) {
            return;
        }
        try {
            redisCache.putHash(RedisKeyBuild.createRedisKey(
                            RedisKeyManage.PROGRAM_RECONCILIATION_DIRTY),
                    String.valueOf(programId), "1", 7, TimeUnit.DAYS);
        } catch (Exception e) {
            log.warn("登记待对账节目失败 programId : {}", programId, e);
        }
    }

    /**
     * 错误处理器的恢复回调：退避重试穷尽（或命中不可重试异常）之后执行。
     * <p>
     * 这里不能再往外抛异常——抛出会让这个分区一直卡在这条消息上（既处理不了、offset 也提交不了），
     * 所以留痕失败只记日志、转人工。
     */
    @Override
    public void accept(ConsumerRecord<?, ?> consumerRecord, Exception e) {
        Object recordValue = consumerRecord.value();
        if (Objects.isNull(recordValue)) {
            log.error("建单消息重试穷尽但消息体为空 topic : {} partition : {} offset : {}",
                    consumerRecord.topic(), consumerRecord.partition(), consumerRecord.offset(), e);
            return;
        }
        String value = String.valueOf(recordValue);
        OrderCreateMq orderCreateMq;
        try {
            orderCreateMq = JSON.parseObject(value, OrderCreateMq.class);
        } catch (Exception parseException) {
            // 消息体本身解析不了：没有订单号也没有节目 id，写了丢弃记录也没法补偿，只留日志
            log.error("建单消息重试穷尽且消息体无法解析 topic : {} partition : {} offset : {} value : {}",
                    consumerRecord.topic(), consumerRecord.partition(), consumerRecord.offset(), value, parseException);
            return;
        }
        try {
            if (!record(orderCreateMq, DiscardOrderReason.CREATE_ORDER_FAIL, e.getMessage())) {
                throw new IllegalStateException("DISCARD_ORDER 与 Kafka DLQ 均写入失败，拒绝提交 offset");
            }
            log.error("建单消息重试穷尽，已写入丢弃记录等待对账回滚 订单号 : {}", orderCreateMq.getOrderNumber(), e);
        } catch (Exception recordException) {
            // 不能静默提交 offset：让 ErrorHandler 感知恢复失败，避免消息永久丢失。
            log.error("写入丢弃记录失败，拒绝提交 offset 订单号 : {}", orderCreateMq.getOrderNumber(), recordException);
            throw recordException instanceof RuntimeException runtimeException
                    ? runtimeException
                    : new IllegalStateException("写入丢弃记录失败", recordException);
        }
    }

    private String reasonMetric(DiscardOrderReason reason) {
        return Objects.equals(reason.getCode(), DiscardOrderReason.CONSUMER_DELAY.getCode())
                ? Metrics.REASON_CREATE_ORDER_DELAY : Metrics.REASON_CREATE_ORDER_FAIL;
    }
}