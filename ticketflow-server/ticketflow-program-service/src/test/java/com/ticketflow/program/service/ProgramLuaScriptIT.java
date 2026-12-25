package com.ticketflow.program.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.ticketflow.enums.BaseCode;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * program-service 位图主链路 Lua 行为测试（真 Redis）：
 * 锁座位图权威校验/落位、余票扣减、自动配座段扫描、位图回滚。
 */
@Testcontainers
class ProgramLuaScriptIT {

    private static final String PREFIX = "it-";
    private static final long PROGRAM_ID = 4001L;
    private static final String TICKET_CATEGORY_ID = "6001";
    private static final String ORDER_NUMBER = "800000000000000123";
    private static final String IDENTIFIER_ID = "reduce_9001_5001";

    @Container
    private static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7")).withExposedPorts(6379);

    private static LettuceConnectionFactory connectionFactory;
    private static StringRedisTemplate redis;
    private static DefaultRedisScript<String> createOrderScript;
    private static DefaultRedisScript<Long> rollbackScript;

    private String remainKey;
    private String recordKey;
    private String accountCountKey;
    private String availBmKey;
    private String soldBmKey;
    private String ownerCatKey;
    private String versionKeyTemplate;
    private String availBmTemplate;
    private String soldBmTemplate;
    private String ownerCatTemplate;

    @BeforeAll
    static void setUp() {
        connectionFactory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        connectionFactory.afterPropertiesSet();
        redis = new StringRedisTemplate(connectionFactory);
        redis.afterPropertiesSet();

        createOrderScript = new DefaultRedisScript<>();
        createOrderScript.setScriptSource(new ResourceScriptSource(
                new ClassPathResource("lua/programDataCreateOrderResolution.lua")));
        createOrderScript.setResultType(String.class);

        rollbackScript = new DefaultRedisScript<>();
        rollbackScript.setScriptSource(new ResourceScriptSource(
                new ClassPathResource("lua/programDataResolution.lua")));
        rollbackScript.setResultType(Long.class);
    }

    @AfterAll
    static void tearDown() {
        if (connectionFactory != null) {
            connectionFactory.destroy();
        }
    }

    @BeforeEach
    void initKeys() {
        remainKey = PREFIX + "remain:" + PROGRAM_ID + ":" + TICKET_CATEGORY_ID;
        recordKey = PREFIX + "record:" + PROGRAM_ID;
        accountCountKey = PREFIX + "account_count:5001:" + PROGRAM_ID;
        availBmKey = PREFIX + "avail_bm:" + PROGRAM_ID + ":" + TICKET_CATEGORY_ID;
        soldBmKey = PREFIX + "sold_bm:" + PROGRAM_ID + ":" + TICKET_CATEGORY_ID;
        ownerCatKey = PREFIX + "owner_cat:" + PROGRAM_ID + ":" + TICKET_CATEGORY_ID;
        versionKeyTemplate = PREFIX + "version:%s:%s";
        availBmTemplate = PREFIX + "avail_bm:%s:%s";
        soldBmTemplate = PREFIX + "sold_bm:%s:%s";
        ownerCatTemplate = PREFIX + "owner_cat:%s:%s";

        redis.getConnectionFactory().getConnection().serverCommands().flushAll();
        redis.opsForHash().put(remainKey, TICKET_CATEGORY_ID, "20");
        redis.opsForValue().set(accountCountKey, "0");
        // denseIdx 0/1 可售
        redis.opsForValue().setBit(availBmKey, 0, true);
        redis.opsForValue().setBit(availBmKey, 1, true);
    }

    private int code(String result) {
        return JSON.parseObject(result).getIntValue("code");
    }

    private JSONObject ticketCount(int count) {
        JSONObject item = new JSONObject();
        item.put("programTicketRemainNumberHashKey", remainKey);
        item.put("ticketCategoryId", TICKET_CATEGORY_ID);
        item.put("ticketCount", count);
        return item;
    }

    private JSONArray seatPayload(long[] seatIds, String price) {
        JSONArray catalog = new JSONArray();
        for (long seatId : seatIds) {
            JSONObject seat = new JSONObject();
            seat.put("id", String.valueOf(seatId));
            seat.put("denseIdx", (int) (seatId - 1));
            seat.put("ticketCategoryId", TICKET_CATEGORY_ID);
            seat.put("rowCode", 1);
            seat.put("colCode", (int) seatId);
            seat.put("seatType", 1);
            seat.put("price", new java.math.BigDecimal(price));
            seat.put("expectedPrice", new java.math.BigDecimal("199"));
            catalog.add(seat);
        }
        JSONObject seatData = new JSONObject();
        seatData.put("seatDataList", catalog.toJSONString());
        JSONArray payload = new JSONArray();
        payload.add(seatData);
        return payload;
    }

    private List<String> baseKeys() {
        List<String> keys = new ArrayList<>();
        keys.add("1");
        keys.add("0");
        keys.add("0");
        keys.add(String.valueOf(PROGRAM_ID));
        keys.add(PREFIX + "record:%s");
        keys.add(IDENTIFIER_ID);
        keys.add("reduce");
        keys.add(accountCountKey);
        keys.add("0");
        return keys;
    }

    private String[] baseArgs(JSONArray ticketCountList, JSONArray seatPayload,
                              int currentPurchaseCount, int perAccountLimit) {
        String[] args = new String[13];
        args[0] = ticketCountList.toJSONString();
        args[1] = seatPayload.toJSONString();
        args[2] = JSON.toJSONString(List.of("5001"));
        args[3] = String.valueOf(perAccountLimit);
        args[4] = String.valueOf(currentPurchaseCount);
        args[5] = "1800";
        args[6] = "604800";
        args[7] = ORDER_NUMBER;
        args[8] = versionKeyTemplate;
        args[9] = "5001";
        args[10] = availBmTemplate;
        args[11] = soldBmTemplate;
        args[12] = ownerCatTemplate;
        return args;
    }

    private String evalCreateOrder(JSONArray ticketCountList, JSONArray seatPayload, int perAccountLimit) {
        int purchaseCount = ticketCountList.stream()
                .mapToInt(item -> ((JSONObject) item).getIntValue("ticketCount")).sum();
        return redis.execute(createOrderScript, baseKeys(),
                (Object[]) baseArgs(ticketCountList, seatPayload, purchaseCount, perAccountLimit));
    }

    private String createOrder(long[] seatIds, int seatCount, int perAccountLimit, String price) {
        JSONArray ticketCountList = new JSONArray();
        ticketCountList.add(ticketCount(seatCount));
        return evalCreateOrder(ticketCountList, seatPayload(seatIds, price), perAccountLimit);
    }

    @Test
    @DisplayName("锁座成功：avail 位清零、owner 归属写入、余票扣减、流水与版本落地")
    void createOrderSuccess() {
        String result = createOrder(new long[]{1L, 2L}, 2, 5, "199");

        assertEquals(0, code(result), "实际: " + result);
        assertEquals("18", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));
        assertEquals(false, redis.opsForValue().getBit(availBmKey, 0));
        assertEquals(false, redis.opsForValue().getBit(availBmKey, 1));
        assertEquals(ORDER_NUMBER, redis.opsForHash().get(ownerCatKey, "0"));
        assertEquals(ORDER_NUMBER, redis.opsForHash().get(ownerCatKey, "1"));
        assertNotNull(redis.opsForHash().get(recordKey, IDENTIFIER_ID));
        assertEquals("1", redis.opsForValue().get(PREFIX + "version:" + PROGRAM_ID + ":all"));
        assertEquals("1", redis.opsForValue().get(PREFIX + "version:" + PROGRAM_ID + ":" + TICKET_CATEGORY_ID));
        assertTrue(result.contains("purchaseSeatList"));
    }

    @Test
    @DisplayName("座位已锁定/已售：位图权威返回 SEAT_LOCK / SEAT_SOLD")
    void seatLockedAndSold() {
        redis.opsForValue().setBit(availBmKey, 0, false);
        assertEquals(BaseCode.SEAT_LOCK.getCode(), code(createOrder(new long[]{1L}, 1, 5, "199")));
        redis.opsForValue().setBit(soldBmKey, 0, true);
        assertEquals(BaseCode.SEAT_SOLD.getCode(), code(createOrder(new long[]{1L}, 1, 5, "199")));
        assertEquals("20", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));
    }

    @Test
    @DisplayName("位图 key 整段缺失：返回 CACHE_NOT_READY")
    void bitmapMissingReturnsCacheNotReady() {
        redis.delete(List.of(availBmKey, soldBmKey));
        assertEquals(BaseCode.CACHE_NOT_READY.getCode(), code(createOrder(new long[]{1L}, 1, 5, "199")));
    }

    @Test
    @DisplayName("余票不足 / 重复座位 / 价格不一致 / count<=0")
    void validationErrors() {
        assertEquals(BaseCode.TICKET_REMAIN_NUMBER_NOT_SUFFICIENT.getCode(),
                code(createOrder(new long[]{1L, 2L}, 2, 5, "199", 1)));
        redis.opsForHash().put(remainKey, TICKET_CATEGORY_ID, "20");
        assertEquals(BaseCode.SEAT_DUPLICATE.getCode(), code(createOrder(new long[]{1L, 1L}, 2, 5, "199")));
        assertEquals(BaseCode.PRICE_ERROR.getCode(), code(createOrder(new long[]{1L}, 1, 5, "198")));
        JSONArray zeroList = new JSONArray();
        zeroList.add(ticketCount(0));
        assertEquals(BaseCode.TICKET_COUNT_NOT_EXIST.getCode(),
                code(evalCreateOrder(zeroList, seatPayload(new long[]{1L}, "199"), 5)));
    }

    @Test
    @DisplayName("同一票档重复出现合并扣减；限购计数累加与缺失 fail-closed")
    void aggregationAndLimits() {
        JSONArray ticketCountList = new JSONArray();
        ticketCountList.add(ticketCount(1));
        ticketCountList.add(ticketCount(1));
        assertEquals(0, code(evalCreateOrder(ticketCountList, seatPayload(new long[]{1L, 2L}, "199"), 5)));
        assertEquals("18", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));

        redis.opsForValue().set(accountCountKey, "4");
        assertEquals(BaseCode.PER_ACCOUNT_PURCHASE_COUNT_OVER_LIMIT.getCode(),
                code(createOrder(new long[]{1L, 2L}, 2, 5, "199")));
        redis.delete(accountCountKey);
        assertEquals(BaseCode.CACHE_NOT_READY.getCode(), code(createOrder(new long[]{1L}, 1, 5, "199")));
    }

    @Test
    @DisplayName("orderNumber 缺失：返回 ORDER_LOCK_STATE_CONFLICT")
    void orderNumberRequired() {
        JSONArray ticketCountList = new JSONArray();
        ticketCountList.add(ticketCount(1));
        String[] args = baseArgs(ticketCountList, seatPayload(new long[]{1L}, "199"), 1, 5);
        args[7] = "";
        assertEquals(BaseCode.ORDER_LOCK_STATE_CONFLICT.getCode(),
                code(redis.execute(createOrderScript, baseKeys(), (Object[]) args)));
    }

    @Test
    @DisplayName("自动配座位图段扫描：4 连空座买 2 张贴左端分配")
    void autoModeBitsetSegmentScan() {
        redis.opsForValue().setBit(availBmKey, 2, true);
        redis.opsForValue().setBit(availBmKey, 3, true);
        JSONArray ticketCountList = new JSONArray();
        ticketCountList.add(ticketCount(2));
        JSONObject seatData = new JSONObject();
        seatData.put("autoMode", true);
        seatData.put("autoCount", 2);
        seatData.put("ticketCategoryId", TICKET_CATEGORY_ID);
        seatData.put("segments", "4|0:4");
        seatData.put("seatIds", "1,2,3,4");
        JSONArray payload = new JSONArray();
        payload.add(seatData);

        String result = evalCreateOrder(ticketCountList, payload, 5);

        assertEquals(0, code(result), "实际: " + result);
        JSONArray purchaseSeats = JSON.parseObject(result).getJSONArray("purchaseSeatList");
        assertEquals(2, purchaseSeats.size());
        assertEquals("1", purchaseSeats.getJSONObject(0).getString("id"));
        assertEquals("2", purchaseSeats.getJSONObject(1).getString("id"));
        assertEquals("5001", purchaseSeats.getJSONObject(0).getString("ticketUserId"));
        assertEquals(false, redis.opsForValue().getBit(availBmKey, 0));
        assertEquals(false, redis.opsForValue().getBit(availBmKey, 1));
        assertEquals(true, redis.opsForValue().getBit(availBmKey, 2));
        assertEquals(true, redis.opsForValue().getBit(availBmKey, 3));
        assertEquals(ORDER_NUMBER, redis.opsForHash().get(ownerCatKey, "0"));
        assertEquals(ORDER_NUMBER, redis.opsForHash().get(ownerCatKey, "1"));
        assertEquals("18", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));
    }

    @Test
    @DisplayName("自动配座跨字节边界段扫描：bit 6..9 跨两字节仍能正确识别连续空闲")
    void autoModeSegmentCrossesByteBoundary() {
        for (int bit = 6; bit <= 9; bit++) {
            redis.opsForValue().setBit(availBmKey, bit, true);
        }
        JSONArray ticketCountList = new JSONArray();
        ticketCountList.add(ticketCount(2));
        JSONObject seatData = new JSONObject();
        seatData.put("autoMode", true);
        seatData.put("autoCount", 2);
        seatData.put("ticketCategoryId", TICKET_CATEGORY_ID);
        seatData.put("segments", "10|6:4");
        seatData.put("seatIds", "1,2,3,4,5,6,7,8,9,10");
        JSONArray payload = new JSONArray();
        payload.add(seatData);

        String result = evalCreateOrder(ticketCountList, payload, 5);

        assertEquals(0, code(result), "实际: " + result);
        assertEquals(false, redis.opsForValue().getBit(availBmKey, 6));
        assertEquals(false, redis.opsForValue().getBit(availBmKey, 7));
        assertEquals(true, redis.opsForValue().getBit(availBmKey, 8));
        assertEquals(true, redis.opsForValue().getBit(availBmKey, 9));
        assertEquals(ORDER_NUMBER, redis.opsForHash().get(ownerCatKey, "6"));
        assertEquals(ORDER_NUMBER, redis.opsForHash().get(ownerCatKey, "7"));
    }

    @Test
    @DisplayName("位图回滚：owner 匹配时释放 avail 位并回补余票，owner 不匹配跳过")
    void bitsetRollback() {
        assertEquals(0, code(createOrder(new long[]{1L, 2L}, 2, 5, "199")));
        String groups = "[{\"ownerCatKey\":\"" + ownerCatKey + "\",\"availKey\":\"" + availBmKey
                + "\",\"soldKey\":\"" + soldBmKey + "\",\"remainKey\":\"" + remainKey
                + "\",\"ticketCategoryId\":\"" + TICKET_CATEGORY_ID + "\",\"indices\":[0,1]}]";
        String[] args = new String[]{versionKeyTemplate, String.valueOf(PROGRAM_ID), ORDER_NUMBER, groups};
        Long migrated = redis.execute(rollbackScript, List.of("0"), (Object[]) args);

        assertEquals(2L, migrated);
        assertEquals(true, redis.opsForValue().getBit(availBmKey, 0));
        assertEquals(true, redis.opsForValue().getBit(availBmKey, 1));
        assertNull(redis.opsForHash().get(ownerCatKey, "0"));
        assertEquals("20", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));

        // 二次回滚幂等（owner 已清空）→ 0
        Long again = redis.execute(rollbackScript, List.of("0"), (Object[]) args);
        assertEquals(0L, again);
        assertEquals("20", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));
    }

    private String createOrder(long[] seatIds, int seatCount, int perAccountLimit, String price, int remain) {
        redis.opsForHash().put(remainKey, TICKET_CATEGORY_ID, String.valueOf(remain));
        return createOrder(seatIds, seatCount, perAccountLimit, price);
    }
}
