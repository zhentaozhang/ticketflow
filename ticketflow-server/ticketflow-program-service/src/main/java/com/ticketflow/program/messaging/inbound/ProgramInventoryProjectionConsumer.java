package com.ticketflow.program.messaging.inbound;

import com.alibaba.fastjson.JSON;
import com.ticketflow.contract.domain.ProgramInventoryProjectionEvent;
import com.ticketflow.program.service.inventory.ProgramInventoryBatchProjector;
import com.ticketflow.util.StringUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 节目库存异步投影 Kafka 消费端：按 programId 分区顺序消费，微批交给投影器。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProgramInventoryProjectionConsumer {

    private final ProgramInventoryBatchProjector projector;

    @KafkaListener(id = "${spring.kafka.consumer.projection-listener-id:programInventoryProjectionListener}",
            topics = "${ticketflow.order.inventory-projection-topic:ticketflow-program_inventory_projection}",
            concurrency = "${spring.kafka.consumer.projection-concurrency:4}")
    public void consume(List<ConsumerRecord<String, String>> records) {
        if (records == null || records.isEmpty()) {
            return;
        }
        List<ProgramInventoryProjectionEvent> events = new ArrayList<>(records.size());
        for (ConsumerRecord<String, String> record : records) {
            String value = record.value();
            if (StringUtil.isEmpty(value)) {
                continue;
            }
            try {
                ProgramInventoryProjectionEvent event =
                        JSON.parseObject(value, ProgramInventoryProjectionEvent.class);
                if (event != null) {
                    events.add(event);
                }
            } catch (Exception e) {
                // 单条解析失败只跳过，避免毒消息卡住整批和分区消费
                log.error("库存投影事件解析失败，跳过 value : {}", value, e);
            }
        }
        if (!events.isEmpty()) {
            projector.projectBatch(events);
        }
    }
}
