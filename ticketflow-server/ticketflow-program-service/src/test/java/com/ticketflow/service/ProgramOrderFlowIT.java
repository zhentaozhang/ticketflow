package com.ticketflow.service;

import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.dto.SeatDto;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.ProgramOrderVersion;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.vo.SeatVo;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 集成测试（IT）：真实 MySQL(ShardingSphere) + Redis + Kafka 下的节目下单成功链路。
 * 覆盖 V2 全异步路径 createNewAsyncAfterLock：Lua 原子扣减（余票/锁座）→ Kafka 建单消息 → 失败码映射。
 * 测试数据来自 sql/cloud/seed/900-seed.sql 的演示节目（programId=4 路由到 ds_0/*_0），
 * 种子不含座位，由 {@link #initSchema()} 补充插入 2 个。
 */
class ProgramOrderFlowIT extends ProgramOrderITBase {

    private static final String CREATE_ORDER_TOPIC = "ticketflow-create_order";

    /** 种子票档：VIP票 299，remain=20 */
    private static final long VIP_TICKET_CATEGORY_ID = 7L;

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

        // Kafka 建单消息（createOrderByMq 同步等待发送成功，方法返回时消息已在 broker）
        List<String> messages = consumeMessages(Duration.ofSeconds(10));
        assertEquals(1, messages.size());
        assertTrue(messages.get(0).contains(orderNumber));
    }

    @Test
    void createNewAsync_座位已锁定_抛座位锁定异常() {
        // 手动向 no_sold 注入 sellStatus=2 的座位 → Lua 命中 40002（SEAT_LOCK）
        SeatVo lockedSeat = new SeatVo();
        lockedSeat.setId(9001L);
        lockedSeat.setTicketCategoryId(VIP_TICKET_CATEGORY_ID);
        lockedSeat.setRowCode(9);
        lockedSeat.setColCode(1);
        lockedSeat.setPrice(new BigDecimal("299"));
        lockedSeat.setSellStatus(2);
        redisCache.putHash(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH,
                PROGRAM_ID, VIP_TICKET_CATEGORY_ID), "9001", lockedSeat, 60, java.util.concurrent.TimeUnit.SECONDS);

        TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class, () -> createV2Order(
                request(PROGRAM_ID, 1L, List.of(2001L),
                        List.of(seat(9001L, VIP_TICKET_CATEGORY_ID, 9, 1, new BigDecimal("299"))), null, null),
                ProgramOrderVersion.V2_VERSION.getValue()));

        assertEquals(BaseCode.SEAT_LOCK.getCode(), ex.getCode());
    }

    @Test
    void createNewAsync_座位不在未售集合但在锁定集合_也报座位已锁定() {
        // 这才是真实并发抢座的形状：座位被锁时就已经从 no_sold 里删掉了，
        // 后到的请求 hget 拿不到它。如果只回报 40001（座位不存在），
        // 用户看到的原因就不对、失败分桶也会跟着错。
        // 所以 Lua 在这个分支里要再查一眼锁定/已售集合（这个用例就是盯它的）。
        long raceSeatId = 9101L;
        SeatVo seatVo = new SeatVo();
        seatVo.setId(raceSeatId);
        seatVo.setTicketCategoryId(VIP_TICKET_CATEGORY_ID);
        seatVo.setRowCode(10);
        seatVo.setColCode(1);
        seatVo.setPrice(new BigDecimal("299"));
        seatVo.setSellStatus(2);
        // 关键：只写进“锁定”集合，no_sold 里根本不存在
        redisCache.putHash(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH,
                PROGRAM_ID, VIP_TICKET_CATEGORY_ID), String.valueOf(raceSeatId), seatVo, 60,
                java.util.concurrent.TimeUnit.SECONDS);
        redisCache.delForHash(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH,
                PROGRAM_ID, VIP_TICKET_CATEGORY_ID), String.valueOf(raceSeatId));

        TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class, () -> createV2Order(
                request(PROGRAM_ID, 1L, List.of(2001L),
                        List.of(seat(raceSeatId, VIP_TICKET_CATEGORY_ID, 10, 1, new BigDecimal("299"))), null, null),
                ProgramOrderVersion.V2_VERSION.getValue()));

        assertEquals(BaseCode.SEAT_LOCK.getCode(), ex.getCode());
    }

    @Test
    void createNewAsync_余票不足_抛余票数量不足异常() {
        // 21 张座位 > 票档 remain 20 → Lua 先校验余票（40011），未触碰座位检查
        List<SeatDto> seatDtoList = new ArrayList<>();
        List<Long> ticketUserIdList = new ArrayList<>();
        for (int i = 0; i < 21; i++) {
            seatDtoList.add(seat(9000L + i, VIP_TICKET_CATEGORY_ID, 9, 1 + i, new BigDecimal("299")));
            ticketUserIdList.add(3000L + i);
        }

        TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class, () -> createV2Order(
                request(PROGRAM_ID, 1L, ticketUserIdList, seatDtoList, null, null),
                ProgramOrderVersion.V2_VERSION.getValue()));

        assertEquals(BaseCode.TICKET_REMAIN_NUMBER_NOT_SUFFICIENT.getCode(), ex.getCode());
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
