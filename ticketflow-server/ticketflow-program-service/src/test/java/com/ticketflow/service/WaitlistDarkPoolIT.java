package com.ticketflow.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scripting.support.ResourceScriptSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 候补暗池撮合真 Redis 测试：有界窗口跳过队头不匹配候补、原子过户且公海位图始终为 0。
 */
@Testcontainers
class WaitlistDarkPoolIT {

    @Container
    private static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7")).withExposedPorts(6379);

    private static LettuceConnectionFactory connectionFactory;
    private static StringRedisTemplate redis;
    private static DefaultRedisScript<String> script;

    @BeforeAll
    static void setUp() {
        connectionFactory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        connectionFactory.afterPropertiesSet();
        redis = new StringRedisTemplate(connectionFactory);
        redis.afterPropertiesSet();
        script = new DefaultRedisScript<>();
        script.setScriptSource(new ResourceScriptSource(
                new ClassPathResource("lua/programSeatDarkPoolMatch.lua")));
        script.setResultType(String.class);
    }

    @AfterAll
    static void tearDown() {
        if (connectionFactory != null) {
            connectionFactory.destroy();
        }
    }

    @BeforeEach
    void reset() {
        redis.getConnectionFactory().getConnection().serverCommands().flushAll();
    }

    @Test
    void shouldSkipHolHeadAndAtomicallyTransferSeats() {
        // 全部可售位图 1（20 座）
        byte[] bytes = new byte[3];
        bytes[0] = (byte) 0xFF;
        bytes[1] = (byte) 0xFF;
        bytes[2] = (byte) 0xF0;
        redis.getConnectionFactory().getConnection()
                .set("it:dp:avail".getBytes(StandardCharsets.UTF_8), bytes);
        // 队头要 4 连座，队尾要 2 连座
        redis.opsForZSet().add("it:dp:zset", "w1:u1:4:1:9001", 1);
        redis.opsForZSet().add("it:dp:zset", "w2:u2:2:1:9002", 2);

        String result = redis.execute(script,
                List.of("it:dp:dark", "it:dp:avail", "it:dp:owner", "it:dp:zset"),
                "[10,11]", "20|0:20", "20");

        JSONObject json = JSON.parseObject(result);
        assertEquals(0, json.getIntValue("code"));
        assertEquals(1, json.getJSONArray("matched").size());
        assertEquals("9002", json.getJSONArray("matched").getJSONObject(0).getString("orderNumber"));

        // 座位原子过户给候补预生成订单，公海 avail 始终 0，暗池位清零
        assertEquals("9002", redis.opsForHash().get("it:dp:owner", "10"));
        assertEquals("9002", redis.opsForHash().get("it:dp:owner", "11"));
        assertEquals(false, redis.opsForValue().getBit("it:dp:avail", 10));
        assertEquals(false, redis.opsForValue().getBit("it:dp:dark", 10));
        assertEquals(false, redis.opsForValue().getBit("it:dp:dark", 11));
        // 队头 4 连座候补保留在队列
        assertEquals(1L, redis.opsForZSet().zCard("it:dp:zset"));
        assertEquals(1.0, redis.opsForZSet().score("it:dp:zset", "w1:u1:4:1:9001"));
    }
}
