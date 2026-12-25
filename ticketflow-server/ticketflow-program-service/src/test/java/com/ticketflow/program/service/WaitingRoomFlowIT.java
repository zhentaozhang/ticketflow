package com.ticketflow.program.service;

import com.ticketflow.redis.RedisCacheClient;
import com.ticketflow.security.AdmissionPassSigner;
import com.ticketflow.program.vo.WaitingRoomVo;
import com.ticketflow.program.waitingroom.WaitingRoomService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 虚拟排队室端到端流程 IT（真实 Redis）：取号 -> 推进水位 -> 放行领证 -> 一次性消费。
 */
@Testcontainers
class WaitingRoomFlowIT {

    @Container
    private static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7")).withExposedPorts(6379);

    private static LettuceConnectionFactory connectionFactory;
    private static StringRedisTemplate redisTemplate;

    private WaitingRoomService service;
    private AdmissionPassSigner signer;

    @BeforeAll
    static void setUpRedis() {
        connectionFactory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        connectionFactory.afterPropertiesSet();
        redisTemplate = new StringRedisTemplate(connectionFactory);
        redisTemplate.afterPropertiesSet();
    }

    @AfterAll
    static void tearDown() {
        if (connectionFactory != null) {
            connectionFactory.destroy();
        }
    }

    @BeforeEach
    void setUp() {
        redisTemplate.getConnectionFactory().getConnection().serverCommands().flushAll();
        signer = new AdmissionPassSigner("v1", "it-secret");
        RedisCacheClient redisCache = new RedisCacheClient(redisTemplate);
        service = new WaitingRoomService(redisCache, signer);
        ReflectionTestUtils.setField(service, "waitingRoomEnabled", true);
        ReflectionTestUtils.setField(service, "directPassMaxInFlight", 0L);
        ReflectionTestUtils.setField(service, "passTtlMillis", 60_000L);
    }

    @Test
    void enterQueuePollAdmitAndConsumePass() {
        WaitingRoomVo queued = service.enter(100L, "u1");
        assertEquals(1L, queued.getSeq());
        assertEquals(false, queued.getAdmitted());

        redisTemplate.opsForValue().set("ticketflow-d_mai_wr_{100}_cursor", "1");

        WaitingRoomVo admitted = service.poll(100L, "u1");
        assertTrue(admitted.getAdmitted());
        assertNotNull(admitted.getAdmissionPass());
        assertTrue(signer.verify(admitted.getAdmissionPass(), "u1", 100L).isPresent());

        assertTrue(service.consumePass(100L, "u1", admitted.getAdmissionPass()));
        assertEquals(false, service.consumePass(100L, "u1", admitted.getAdmissionPass()));
    }
}
