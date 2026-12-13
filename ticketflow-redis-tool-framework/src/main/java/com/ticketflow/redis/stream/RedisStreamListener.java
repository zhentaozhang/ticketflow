package com.ticketflow.redis.stream;

import com.ticketflow.trace.TraceContextHandle;
import com.ticketflow.trace.TraceContextUtil;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.stream.ObjectRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.stream.StreamListener;

/**
 * Redis Stream监听器。实现StreamListener接口，持续消费Stream中的消息并委托给MessageConsumer处理。
 */
@Slf4j
@AllArgsConstructor
public class RedisStreamListener implements StreamListener<String, ObjectRecord<String, String>> {
    
    private final MessageConsumer messageConsumer;
    

    @Override
    public void onMessage(ObjectRecord<String, String> message) {
        RecordId messageId = message.getId();
        String streamName = message.getStream();
        String rawValue = message.getValue();
        // ObjectRecord 的 id/stream 由反序列化结果填充，容器在消息体异常时可能给到 null，
        // 直接往下走会在 StreamRecords 里 NPE 且丢掉堆栈语义，这里提前拦成一条可排查的告警。
        if (messageId == null || streamName == null || rawValue == null) {
            log.warn("redis stream 收到不完整消息，已跳过 streamName : {}, messageId : {}", streamName, messageId);
            return;
        }
        TraceContextUtil.UnwrapResult unwrapResult = TraceContextUtil.unwrap(rawValue);
        try (TraceContextHandle handle = TraceContextUtil.openScope(unwrapResult.getHeaders())) {
            log.info("redis stream 消费到了数据 messageId : {}, streamName : {}, message : {}",
                    messageId, streamName, unwrapResult.getPayload());
            ObjectRecord<String, String> unwrappedRecord = StreamRecords.newRecord()
                    .in(streamName)
                    .withId(messageId)
                    .ofObject(unwrapResult.getPayload());
            messageConsumer.accept(unwrappedRecord);
        } catch (Exception e) {
            // broadcast（XREAD）没有 PEL：读取位置随批次推进，抛出去只会被容器的 errorHandler
            // 记一条日志，这条失效通知就永久消失。这里吞掉并显式告警，让"某次失效丢了"可定位，
            // 而不是把一个已经处理不了的消息再抛给容器。
            // 兜底由本地缓存 TTL（LocalCacheTtl）提供：最坏情况旧数据多看几分钟。
            log.error("redis stream 消费失败，该条失效通知丢失（本地缓存靠 TTL 兜底）streamName : {}, messageId : {}",
                    streamName, messageId, e);
        }
    }
}