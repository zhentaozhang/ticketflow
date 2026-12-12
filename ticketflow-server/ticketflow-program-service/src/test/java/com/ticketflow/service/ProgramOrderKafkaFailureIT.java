package com.ticketflow.service;

import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.dto.SeatDto;
import com.ticketflow.enums.ProgramOrderVersion;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.redis.RedisKeyBuild;
import org.apache.kafka.common.KafkaException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 集成测试（IT）：Kafka 建单消息发送失败时，Redis 缓存自动回滚。
 * 覆盖 V2 异步路径 createNewAsyncAfterLock 的失败分支：Lua 原子扣减（余票/锁座）→ Kafka 发送失败
 * → createOrderByMq 失败回调调用 rollbackProgramCache(CANCEL) 反向恢复缓存 → 抛异常。
 * 通过 @MockBean 替换 KafkaTemplate 令 send 返回失败 future（不依赖真实 broker 故障，确定性触发）。
 */
class ProgramOrderKafkaFailureIT extends ProgramOrderITBase {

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

    @MockBean
    private KafkaTemplate<String, String> kafkaTemplate;

    @BeforeEach
    void mockKafkaSendFailure() {
        when(kafkaTemplate.send(anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new KafkaException("mock send failure")));
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new KafkaException("mock send failure")));
    }

    @Test
    void createNewAsync_kafka发送失败_缓存回滚并抛异常() {
        Long userId = 20260808L;
        List<SeatDto> seatDtoList = List.of(
                seat(1L, NORMAL_TICKET_CATEGORY_ID, 1, 1, new BigDecimal("199")),
                seat(2L, NORMAL_TICKET_CATEGORY_ID, 1, 2, new BigDecimal("199")));

        // prepareProgramCacheForCreate 会先预热 remain/seat 缓存（从 DB 读），
        // 预热后 remain=20（种子），座位 1/2 处于 NO_SOLD
        TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class, () -> createV2Order(
                request(PROGRAM_ID, userId, List.of(1001L, 1002L), seatDtoList, null, null),
                ProgramOrderVersion.V2_VERSION.getValue()));
        assertNotNull(ex);

        // 回滚断言：余票恢复 20（扣减 2 后回补）
        Object remain = stringRedisTemplate.opsForHash().get(
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_TICKET_REMAIN_NUMBER_HASH_RESOLUTION,
                        PROGRAM_ID, NORMAL_TICKET_CATEGORY_ID).getRelKey(),
                String.valueOf(NORMAL_TICKET_CATEGORY_ID));
        assertEquals("20", remain);

        // 回滚断言：座位 1/2 从 lock 移回 no_sold
        RedisKeyBuild noSoldKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH, PROGRAM_ID, NORMAL_TICKET_CATEGORY_ID);
        RedisKeyBuild lockKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH, PROGRAM_ID, NORMAL_TICKET_CATEGORY_ID);
        assertNotNull(stringRedisTemplate.opsForHash().get(noSoldKey.getRelKey(), "1"));
        assertNotNull(stringRedisTemplate.opsForHash().get(noSoldKey.getRelKey(), "2"));
        assertNull(stringRedisTemplate.opsForHash().get(lockKey.getRelKey(), "1"));
        assertNull(stringRedisTemplate.opsForHash().get(lockKey.getRelKey(), "2"));
    }
}