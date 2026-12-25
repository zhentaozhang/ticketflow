package com.ticketflow.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Bitset 座位分配脚本真 Redis 测试：防孤座优先级、4 连座贴左、显式选座与并发零冲突。
 */
@Testcontainers
class ProgramSeatBitsetAllocateIT {

    @Container
    private static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7")).withExposedPorts(6379);

    private static LettuceConnectionFactory connectionFactory;
    private static StringRedisTemplate redis;
    private static DefaultRedisScript<String> allocateScript;

    private static final String AVAIL_KEY = "it:avail_bm";
    private static final String SOLD_KEY = "it:sold_bm";
    private static final String OWNER_KEY = "it:owner";
    private static final String REMAIN_KEY = "it:remain";
    private static final String VERSION_KEY = "it:version";

    @BeforeAll
    static void setUp() {
        connectionFactory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        connectionFactory.afterPropertiesSet();
        redis = new StringRedisTemplate(connectionFactory);
        redis.afterPropertiesSet();
        allocateScript = new DefaultRedisScript<>();
        allocateScript.setScriptSource(new ResourceScriptSource(
                new ClassPathResource("lua/programSeatBitsetAllocate.lua")));
        allocateScript.setResultType(String.class);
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

    private void initBitmap(int totalSeats, String availBits, long remain) {
        // availBits 从左到右：1=可售，0=不可售/占用
        byte[] bytes = new byte[(totalSeats + 7) / 8];
        for (int i = 0; i < totalSeats && i < availBits.length(); i++) {
            if (availBits.charAt(i) == '1') {
                bytes[i >>> 3] |= (byte) (1 << (7 - (i & 7)));
            }
        }
        redis.getConnectionFactory().getConnection()
                .set(AVAIL_KEY.getBytes(java.nio.charset.StandardCharsets.UTF_8), bytes);
        redis.opsForHash().put(REMAIN_KEY, "60", String.valueOf(remain));
    }

    private String allocate(String mode, String orderNumber, int need, String explicitJson, String descriptor) {
        return redis.execute(allocateScript,
                List.of(AVAIL_KEY, SOLD_KEY, OWNER_KEY, REMAIN_KEY, VERSION_KEY),
                mode, "60", orderNumber, String.valueOf(need), explicitJson, descriptor);
    }

    private List<Integer> indices(String result) {
        JSONObject json = JSON.parseObject(result);
        List<Integer> list = new ArrayList<>();
        if (json.getJSONArray("denseIndices") != null) {
            json.getJSONArray("denseIndices").forEach(v -> list.add(((Number) v).intValue()));
        }
        return list;
    }

    @Test
    @DisplayName("防孤座：两排 3 空 vs 4 空，买 2 张必须优先选 4 空排留 2 连座")
    void antiOrphanShouldPreferLongerRow() {
        initBitmap(7, "1111111", 7);
        // Row A: [0,1,2] 3 空; Row B: [3,4,5,6] 4 空
        String result = allocate("auto", "100000001", 2, "[]", "7|0:3,3:4");

        assertEquals(0, JSON.parseObject(result).getIntValue("code"));
        assertEquals(List.of(3, 4), indices(result));
    }

    @Test
    @DisplayName("Exact-Fit 优先：存在恰好 2 连空排时最优先选它")
    void exactFitFirst() {
        initBitmap(9, "111111111", 9);
        // Row A 3 空, Row B 4 空, Row C 2 空
        String result = allocate("auto", "100000001", 2, "[]", "9|0:3,3:4,7:2");

        assertEquals(0, JSON.parseObject(result).getIntValue("code"));
        assertEquals(List.of(7, 8), indices(result));
    }

    @Test
    @DisplayName("4 连空座买 2 张必须分左端 [0,1]，剩下 [2,3] 连续 2 座")
    void fourSeatsBuyTwoShouldSplitLeftEdge() {
        initBitmap(4, "1111", 4);

        String result = allocate("auto", "100000002", 2, "[]", "4|0:4");

        assertEquals(0, JSON.parseObject(result).getIntValue("code"));
        assertEquals(List.of(0, 1), indices(result));
        assertEquals("2", redis.opsForHash().get(REMAIN_KEY, "60"));
        assertEquals("100000002", redis.opsForHash().get(OWNER_KEY, "0"));
        assertEquals("100000002", redis.opsForHash().get(OWNER_KEY, "1"));
    }

    @Test
    @DisplayName("显式选座：已售返回 300302，已锁返回 300301")
    void explicitSeatErrors() {
        initBitmap(4, "1111", 4);
        // 手工把 1 号置为已售、2 号置为已锁
        redis.opsForValue().setBit(AVAIL_KEY, 1, false);
        redis.opsForValue().setBit(SOLD_KEY, 1, true);
        redis.opsForValue().setBit(AVAIL_KEY, 2, false);
        redis.opsForHash().put(OWNER_KEY, "2", "999");

        String sold = allocate("explicit", "100000003", 1, "[1]", "");
        assertEquals(300302, JSON.parseObject(sold).getIntValue("code"));
        String locked = allocate("explicit", "100000004", 1, "[2]", "");
        assertEquals(300301, JSON.parseObject(locked).getIntValue("code"));

        String ok = allocate("explicit", "100000005", 2, "[0,3]", "");
        assertEquals(0, JSON.parseObject(ok).getIntValue("code"));
        assertEquals(List.of(0, 3), indices(ok));
    }

    @Test
    @DisplayName("多并发无锁自动配座：零冲突、零双卖、BITCOUNT(avail)=总数-已分配")
    void concurrentAutoAllocateShouldNotConflict() throws Exception {
        int totalSeats = 800;
        StringBuilder bits = new StringBuilder();
        for (int i = 0; i < totalSeats; i++) {
            bits.append('1');
        }
        initBitmap(totalSeats, bits.toString(), totalSeats);
        String descriptor = totalSeats + "|0:" + totalSeats;

        int threads = 16;
        int perThread = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> futures = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            final int threadIndex = t;
            futures.add(pool.submit(() -> {
                start.await();
                String last = null;
                for (int i = 0; i < perThread; i++) {
                    String orderNumber = "100" + threadIndex + String.format("%04d", i);
                    last = allocate("auto", orderNumber, 2, "[]", descriptor);
                    if (JSON.parseObject(last).getIntValue("code") != 0) {
                        return last;
                    }
                }
                return last;
            }));
        }
        start.countDown();
        for (Future<String> future : futures) {
            String result = future.get(60, TimeUnit.SECONDS);
            assertEquals(0, JSON.parseObject(result).getIntValue("code"), result);
        }
        pool.shutdownNow();

        long allocatedSeats = (long) threads * perThread * 2;
        Long available = redis.getConnectionFactory().getConnection().bitCount(AVAIL_KEY.getBytes());
        assertTrue(available != null);
        assertEquals(totalSeats - allocatedSeats, available);
        assertEquals(String.valueOf(totalSeats - allocatedSeats),
                redis.opsForHash().get(REMAIN_KEY, "60"));
    }
}
