package com.ticketflow.service;

import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.dto.SeatDto;
import com.ticketflow.enums.ProgramOrderVersion;
import com.ticketflow.redis.RedisKeyBuild;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 集成测试（IT）：真实 MySQL(ShardingSphere) + Redis + Kafka 下的节目下单成功链路。
 * 覆盖 V2 全异步路径 createNewAsyncAfterLock：Lua 原子扣减（余票/锁座）→ Kafka 建单消息 → 失败码映射。
 * 测试数据来自 sql/cloud/seed/900-seed.sql 的演示节目（programId=4 路由到 ds_0/*_0），
 * 种子不含座位，由 {@link #initSchema()} 补充插入 2 个。
 */
class ProgramOrderFlowIT extends ProgramOrderITBase {

    private static final String CREATE_ORDER_TOPIC = "ticketflow-create_order";

    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName.parse("mysql:8.0"))
            .withPassword("root");

    @Container
    private static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7"))
            .withExposedPorts(6379);

    @Container
    private static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:3.7.0"));

    @DynamicPropertySource
    static void dynamicProps(DynamicPropertyRegistry registry) {
        applyDynamicProps(registry, MYSQL, REDIS, KAFKA);
    }

    @BeforeAll
    static void initSchema() throws Exception {
        prepareSchema(MYSQL);
    }

    @Test
    void createNewAsync_选座成功_余票扣减座位锁定并发送kafka() throws Exception {
        Long userId = 20260808L;
        List<SeatDto> seatDtoList = List.of(
                seat(1L, NORMAL_TICKET_CATEGORY_ID, 1, 1, new BigDecimal("199")),
                seat(2L, NORMAL_TICKET_CATEGORY_ID, 1, 2, new BigDecimal("199")));

        String orderNumber = createV2Order(
                request(PROGRAM_ID, userId, List.of(1001L, 1002L), seatDtoList, null, null),
                ProgramOrderVersion.V2_VERSION.getValue());

        assertNotNull(orderNumber);

        // 余票 20 -> 18
        Object remain = stringRedisTemplate.opsForHash().get(
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_TICKET_REMAIN_NUMBER_HASH_RESOLUTION,
                        PROGRAM_ID, NORMAL_TICKET_CATEGORY_ID).getRelKey(),
                String.valueOf(NORMAL_TICKET_CATEGORY_ID));
        assertEquals("18", remain);

        // 座位 1-1/1-2 从 no_sold 移入 lock
        RedisKeyBuild noSoldKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH, PROGRAM_ID, NORMAL_TICKET_CATEGORY_ID);
        RedisKeyBuild lockKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH, PROGRAM_ID, NORMAL_TICKET_CATEGORY_ID);
        assertNull(stringRedisTemplate.opsForHash().get(noSoldKey.getRelKey(), "1"));
        assertNotNull(stringRedisTemplate.opsForHash().get(lockKey.getRelKey(), "1"));

        // 位图为权威座位状态：denseIdx 0/1 的 avail bit 清零，票档 owner 归属写入订单号
        String availBmKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_AVAIL_BITMAP, PROGRAM_ID, NORMAL_TICKET_CATEGORY_ID).getRelKey();
        String ownerCatKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_LOCK_OWNER_CATEGORY, PROGRAM_ID, NORMAL_TICKET_CATEGORY_ID).getRelKey();
        assertEquals(Boolean.FALSE, stringRedisTemplate.opsForValue().getBit(availBmKey, 0));
        assertEquals(Boolean.FALSE, stringRedisTemplate.opsForValue().getBit(availBmKey, 1));
        assertEquals(orderNumber, stringRedisTemplate.opsForHash().get(ownerCatKey, "0"));
        assertEquals(orderNumber, stringRedisTemplate.opsForHash().get(ownerCatKey, "1"));

        // Kafka 建单消息（createOrderByMq 同步等待发送成功，方法返回时消息已在 broker）
        List<String> messages = consumeMessages(Duration.ofSeconds(10));
        assertEquals(1, messages.size());
        assertTrue(messages.get(0).contains(orderNumber));
    }

    private List<String> consumeMessages(Duration timeout) {
        Properties props = new Properties();
        props.put("bootstrap.servers", KAFKA.getBootstrapServers());
        props.put("group.id", "it-consumer-" + System.nanoTime());
        props.put("key.deserializer", StringDeserializer.class.getName());
        props.put("value.deserializer", StringDeserializer.class.getName());
        props.put("auto.offset.reset", "earliest");
        List<String> messages = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props)) {
            consumer.subscribe(List.of(CREATE_ORDER_TOPIC));
            long deadline = System.currentTimeMillis() + timeout.toMillis();
            while (System.currentTimeMillis() < deadline && messages.isEmpty()) {
                ConsumerRecords<String, String> records = consumer.poll(Duration.ofMillis(500));
                records.forEach(record -> messages.add(record.value()));
            }
        }
        return messages;
    }
}
