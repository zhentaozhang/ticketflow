package com.ticketflow.program.service;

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
import static org.junit.jupiter.api.Assertions.assertTrue;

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
    private static DefaultRedisScript<String> flushScript;
    private static DefaultRedisScript<String> dueScript;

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
        flushScript = new DefaultRedisScript<>();
        flushScript.setScriptSource(new ResourceScriptSource(
                new ClassPathResource("lua/programSeatDarkPoolFlush.lua")));
        flushScript.setResultType(String.class);
        dueScript = new DefaultRedisScript<>();
        dueScript.setScriptSource(new ResourceScriptSource(
                new ClassPathResource("lua/programSeatDarkPoolDue.lua")));
        dueScript.setResultType(String.class);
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

    @Test
    void flushShouldReturnUnmatchedDarkPoolSeatsToPublicPool() {
        byte[] bytes = new byte[2];
        bytes[0] = (byte) 0xF0;
        bytes[1] = 0;
        redis.getConnectionFactory().getConnection()
                .set("it:fl:avail".getBytes(StandardCharsets.UTF_8), bytes);
        // 暗池里 2、3 号位（对应 avail 已为 0）
        redis.opsForValue().setBit("it:fl:dark", 2, true);
        redis.opsForValue().setBit("it:fl:dark", 3, true);
        redis.opsForHash().put("it:fl:owner", "2", "9001");

        String result = redis.execute(flushScript,
                List.of("it:fl:dark", "it:fl:avail", "it:fl:owner"));

        assertEquals(0, JSON.parseObject(result).getIntValue("code"));
        assertEquals(2, JSON.parseObject(result).getJSONArray("indices").size());
        assertEquals(true, redis.opsForValue().getBit("it:fl:avail", 2));
        assertEquals(true, redis.opsForValue().getBit("it:fl:avail", 3));
        assertEquals(false, redis.opsForValue().getBit("it:fl:dark", 2));
        assertEquals(null, redis.opsForHash().get("it:fl:owner", "2"));
    }

    @Test
    void unmatchedDarkPoolSeatsShouldBeScheduledForDelayedFlush() {
        byte[] bytes = new byte[2];
        bytes[0] = (byte) 0xF0;
        bytes[1] = 0;
        redis.getConnectionFactory().getConnection()
                .set("it:dl:avail".getBytes(StandardCharsets.UTF_8), bytes);
        // 无候补单：释放座位进入暗池后应写入延迟回流 ZSet
        redis.opsForZSet().add("it:dl:zset", "w1:u1:4:1:9001", 1);

        String result = redis.execute(script,
                List.of("it:dl:dark", "it:dl:avail", "it:dl:owner", "it:dl:zset", "it:dl:delayed"),
                "[2,3]", "20|0:20", "20", "5001", "7001");

        assertEquals(0, JSON.parseObject(result).getIntValue("code"));
        assertEquals(1L, redis.opsForZSet().zCard("it:dl:delayed"));
        Double score = redis.opsForZSet().score("it:dl:delayed", "5001:7001");
        assertTrue(score != null && score > 0);

        // 到期后由延迟任务取出并移除
        String dueResult = redis.execute(dueScript, List.of("it:dl:delayed"),
                String.valueOf(Long.MAX_VALUE / 2), "50");
        assertEquals(1, JSON.parseArray(dueResult).size());
        assertEquals("5001:7001", JSON.parseArray(dueResult).getString(0));
        assertEquals(0L, redis.opsForZSet().zCard("it:dl:delayed"));
    }

    @Test
    void releasedSeatLockedByNewOrderShouldNotBeOverwritten() {
        // 位 2、3 原本可售；位 2 已被新订单锁定（avail=0 且 owner 非空），位 3 仍公海可售
        byte[] bytes = new byte[1];
        bytes[0] = (byte) 0xF0;
        redis.getConnectionFactory().getConnection()
                .set("it:ov:avail".getBytes(StandardCharsets.UTF_8), bytes);
        redis.opsForValue().setBit("it:ov:avail", 2, false);
        redis.opsForHash().put("it:ov:owner", "2", "newOrder");

        String result = redis.execute(script,
                List.of("it:ov:dark", "it:ov:avail", "it:ov:owner", "it:ov:zset"),
                "[2,3]", "20|0:20", "20");

        assertEquals(0, JSON.parseObject(result).getIntValue("code"));
        // 被新订单锁定的位 2 不被暗池释放覆盖
        assertEquals("newOrder", redis.opsForHash().get("it:ov:owner", "2"));
        assertEquals(false, redis.opsForValue().getBit("it:ov:avail", 2));
        assertEquals(false, redis.opsForValue().getBit("it:ov:dark", 2));
        // 位 3 正常进入暗池
        assertEquals(true, redis.opsForValue().getBit("it:ov:dark", 3));
        assertEquals(false, redis.opsForValue().getBit("it:ov:avail", 3));
    }

    @Test
    void rollbackShouldReleaseOnlySeatsOwnedByPreOrder() {
        byte[] bytes = new byte[2];
        redis.getConnectionFactory().getConnection()
                .set("it:rb:avail".getBytes(StandardCharsets.UTF_8), bytes);
        redis.opsForHash().put("it:rb:owner", "10", "9001");
        redis.opsForHash().put("it:rb:owner", "11", "otherOrder");

        DefaultRedisScript<Long> rollback = new DefaultRedisScript<>();
        rollback.setScriptSource(new ResourceScriptSource(
                new ClassPathResource("lua/programSeatDarkPoolRollback.lua")));
        rollback.setResultType(Long.class);

        Long rolledBack = redis.execute(rollback, List.of("it:rb:avail", "it:rb:owner"),
                "[10,11]", "9001");

        assertEquals(1L, rolledBack);
        assertEquals(true, redis.opsForValue().getBit("it:rb:avail", 10));
        assertEquals(null, redis.opsForHash().get("it:rb:owner", "10"));
        assertEquals(false, redis.opsForValue().getBit("it:rb:avail", 11));
        assertEquals("otherOrder", redis.opsForHash().get("it:rb:owner", "11"));
    }
}
