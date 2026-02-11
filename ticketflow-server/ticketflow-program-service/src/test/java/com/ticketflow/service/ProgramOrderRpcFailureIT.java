package com.ticketflow.service;

import com.ticketflow.client.OrderClient;
import com.ticketflow.common.ApiResponse;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.dto.SeatDto;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.redis.RedisKeyBuild;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 集成测试（IT）：RPC 调 order-service 建单失败时，Redis 缓存自动回滚。
 * 覆盖同步路径 createNew 的失败分支：Lua 原子扣减（余票/锁座）→ RPC 返回失败码
 * → createOrderByRpc 调用 rollbackProgramCache(CANCEL) 反向恢复缓存 → 抛异常。
 * 通过 @MockBean 替换 OrderClient（Feign）令 create 返回失败响应（it 环境 order-service 未启动）。
 */
class ProgramOrderRpcFailureIT extends ProgramOrderITBase {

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
    private OrderClient orderClient;

    @BeforeEach
    void mockOrderClientFailure() {
        when(orderClient.create(any())).thenReturn(ApiResponse.error(BaseCode.SYSTEM_ERROR));
    }

    @Test
    void createNew_rpc创建订单失败_缓存回滚并抛异常() {
        Long userId = 20260808L;
        List<SeatDto> seatDtoList = List.of(
                seat(1L, NORMAL_TICKET_CATEGORY_ID, 1, 1, new BigDecimal("199")),
                seat(2L, NORMAL_TICKET_CATEGORY_ID, 1, 2, new BigDecimal("199")));

        // prepareProgramCacheForCreate 会先预热 remain/seat 缓存（从 DB 读），
        // 预热后 remain=20（种子），座位 1/2 处于 NO_SOLD
        TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class, () -> programOrderService.createNew(
                request(PROGRAM_ID, userId, List.of(1001L, 1002L), seatDtoList, null, null), 1));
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