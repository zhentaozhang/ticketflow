package com.ticketflow.program.service;

import com.alibaba.fastjson.JSON;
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

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 虚拟排队室 Lua 真 Redis 测试：取号幂等、水位放行、通行证一次性消费。
 */
@Testcontainers
class WaitingRoomLuaIT {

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
                new ClassPathResource("lua/waitingRoomJoinAndPoll.lua")));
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

    private String eval(String action, String userId, String seq) {
        return redis.execute(script,
                List.of("it:wr:seq", "it:wr:user_seq", "it:wr:cursor", "it:wr:used_bm"),
                action, userId, seq);
    }

    @Test
    void enterIdempotentPollAdmitAndConsumeOnce() {
        String first = eval("enter", "u1", "0");
        assertEquals(1L, JSON.parseObject(first).getLongValue("seq"));
        assertEquals(false, JSON.parseObject(first).getBooleanValue("admitted"));

        // 同一用户重复 enter 返回原号
        String again = eval("enter", "u1", "0");
        assertEquals(1L, JSON.parseObject(again).getLongValue("seq"));

        // 推进水位到 1 后 poll 放行
        redis.opsForValue().set("it:wr:cursor", "1");
        String polled = eval("poll", "u1", "0");
        assertEquals(true, JSON.parseObject(polled).getBooleanValue("admitted"));

        // 通行证一次性消费
        String consumed = eval("consume", "u1", "1");
        assertEquals(0, JSON.parseObject(consumed).getIntValue("code"));
        String reused = eval("consume", "u1", "1");
        assertEquals(300510, JSON.parseObject(reused).getIntValue("code"));
    }
}
