package com.ticketflow.order.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.ticketflow.enums.SellStatus;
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

/**
 * OrderProgramDataResolution.lua 真 Redis 测试：位图权威的支付/取消/退款状态迁移。
 */
@Testcontainers
class OrderLuaScriptIT {

    private static final String PREFIX = "it-order-";
    private static final long PROGRAM_ID = 5001L;
    private static final String TICKET_CATEGORY_ID = "7001";
    private static final String ORDER_NUMBER = "800000000000000456";
    private static final String IDENTIFIER_ID = "changeStatus_9101_6001";

    @Container
    private static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7")).withExposedPorts(6379);

    private static LettuceConnectionFactory connectionFactory;
    private static StringRedisTemplate redis;
    private static DefaultRedisScript<Long> script;

    private String remainKey;
    private String availBmKey;
    private String soldBmKey;
    private String ownerCatKey;
    private String recordKey;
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
        script = new DefaultRedisScript<>();
        script.setScriptSource(new ResourceScriptSource(
                new ClassPathResource("lua/OrderProgramDataResolution.lua")));
        script.setResultType(Long.class);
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
        availBmKey = PREFIX + "avail_bm:" + PROGRAM_ID + ":" + TICKET_CATEGORY_ID;
        soldBmKey = PREFIX + "sold_bm:" + PROGRAM_ID + ":" + TICKET_CATEGORY_ID;
        ownerCatKey = PREFIX + "owner_cat:" + PROGRAM_ID + ":" + TICKET_CATEGORY_ID;
        recordKey = PREFIX + "record:" + PROGRAM_ID;
        versionKeyTemplate = PREFIX + "version:%s:%s";
        availBmTemplate = PREFIX + "avail_bm:%s:%s";
        soldBmTemplate = PREFIX + "sold_bm:%s:%s";
        ownerCatTemplate = PREFIX + "owner_cat:%s:%s";

        redis.getConnectionFactory().getConnection().serverCommands().flushAll();
        // 座位 1/2（denseIdx 0/1）被本单锁定：avail=0、owner 归属本单；余票 18
        redis.opsForHash().put(remainKey, TICKET_CATEGORY_ID, "18");
        redis.opsForValue().setBit(availBmKey, 0, false);
        redis.opsForValue().setBit(availBmKey, 1, false);
        redis.opsForHash().put(ownerCatKey, "0", ORDER_NUMBER);
        redis.opsForHash().put(ownerCatKey, "1", ORDER_NUMBER);
    }

    private void execute(int operateStatus, long[] seatIds, int requestedCount) {
        eval(operateStatus, seatIds, requestedCount, ORDER_NUMBER);
    }

    private Object eval(int operateStatus, long[] seatIds, int requestedCount, String orderNumber) {
        JSONArray addSeatDataList = new JSONArray();
        JSONObject addSeatData = new JSONObject();
        List<String> seatDataList = new ArrayList<>();
        for (long seatId : seatIds) {
            seatDataList.add(String.valueOf(seatId));
            JSONObject seat = new JSONObject();
            seat.put("id", String.valueOf(seatId));
            seat.put("ticketCategoryId", TICKET_CATEGORY_ID);
            seat.put("denseIdx", (int) (seatId - 1));
            seat.put("sellStatus", operateStatus == 3 ? SellStatus.SOLD.getCode() : SellStatus.NO_SOLD.getCode());
            seatDataList.add(seat.toJSONString());
        }
        addSeatData.put("seatDataList", seatDataList);
        addSeatDataList.add(addSeatData);

        JSONArray ticketCategoryList = new JSONArray();
        JSONObject ticketCategory = new JSONObject();
        ticketCategory.put("programTicketRemainNumberHashKey", remainKey);
        ticketCategory.put("ticketCategoryId", TICKET_CATEGORY_ID);
        ticketCategory.put("count", requestedCount);
        ticketCategoryList.add(ticketCategory);

        JSONArray seatUserList = new JSONArray();
        for (long seatId : seatIds) {
            JSONObject item = new JSONObject();
            item.put("seatId", String.valueOf(seatId));
            item.put("ticketUserId", "6001");
            seatUserList.add(item);
        }

        List<String> keys = new ArrayList<>();
        keys.add(String.valueOf(operateStatus));
        keys.add(String.valueOf(PROGRAM_ID));
        keys.add(PREFIX + "record:%s");
        keys.add(IDENTIFIER_ID);
        keys.add(operateStatus == 2 || operateStatus == 4 ? "increase" : "changeStatus");
        keys.add("0");

        String[] args = new String[11];
        args[0] = "[]";
        args[1] = addSeatDataList.toJSONString();
        args[2] = ticketCategoryList.toJSONString();
        args[3] = seatUserList.toJSONString();
        args[4] = "1800";
        args[5] = "604800";
        args[6] = orderNumber;
        args[7] = versionKeyTemplate;
        args[8] = availBmTemplate;
        args[9] = soldBmTemplate;
        args[10] = ownerCatTemplate;
        return redis.execute(script, keys, (Object[]) args);
    }

    @Test
    @DisplayName("支付：avail 保持 0、sold 置 1、owner 清空、余票不变、流水写入")
    void payMovesSeatsToSold() {
        execute(3, new long[]{1L, 2L}, 2);

        assertEquals(true, redis.opsForValue().getBit(soldBmKey, 0), "支付后 sold bit=1");
        assertEquals(true, redis.opsForValue().getBit(soldBmKey, 1));
        assertEquals(false, redis.opsForValue().getBit(availBmKey, 0));
        assertNull(redis.opsForHash().get(ownerCatKey, "0"), "支付后票档 owner 清空");
        assertEquals("18", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));
        assertEquals("1", redis.opsForValue().get(PREFIX + "version:" + PROGRAM_ID + ":all"));
        assertNotNull(JSON.parseObject((String) redis.opsForHash().get(recordKey, IDENTIFIER_ID)));
    }

    @Test
    @DisplayName("支付：owner 不属于本单时跳过，不改位图")
    void paySkippedWhenOwnerMismatch() {
        redis.opsForHash().put(ownerCatKey, "0", "800000000000000999");

        execute(3, new long[]{1L}, 1);

        assertEquals(false, redis.opsForValue().getBit(soldBmKey, 0));
        assertEquals("800000000000000999", redis.opsForHash().get(ownerCatKey, "0"));
        assertEquals("18", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));
    }

    @Test
    @DisplayName("支付重复执行：第二次空操作，不重复写")
    void payIdempotent() {
        execute(3, new long[]{1L}, 1);
        execute(3, new long[]{1L}, 1);

        assertEquals("18", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));
        assertEquals(true, redis.opsForValue().getBit(soldBmKey, 0));
    }

    @Test
    @DisplayName("取消：avail 恢复 1、sold 清 0、owner 清空、余票按实际迁移数回补")
    void cancelRestoresRemain() {
        execute(2, new long[]{1L, 2L}, 2);

        assertEquals(true, redis.opsForValue().getBit(availBmKey, 0));
        assertEquals(true, redis.opsForValue().getBit(availBmKey, 1));
        assertEquals(false, redis.opsForValue().getBit(soldBmKey, 0));
        assertNull(redis.opsForHash().get(ownerCatKey, "0"));
        assertEquals("20", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));
    }

    @Test
    @DisplayName("取消：请求 count 写错不影响——余票只按实际迁移座位数回补")
    void cancelUsesActualMovedCountNotRequestedCount() {
        execute(2, new long[]{1L}, 5);
        assertEquals("19", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));
    }

    @Test
    @DisplayName("取消：owner 不匹配时不放锁也不补余票")
    void cancelSkippedWhenOwnerMismatch() {
        redis.opsForHash().put(ownerCatKey, "0", "800000000000000999");

        execute(2, new long[]{1L}, 1);

        assertEquals("18", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));
        assertEquals(false, redis.opsForValue().getBit(availBmKey, 0));
    }

    @Test
    @DisplayName("退款：从 sold 回到 avail，余票回补")
    void refundMovesSoldBackToNoSold() {
        execute(3, new long[]{1L, 2L}, 2);
        assertEquals("18", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));

        execute(4, new long[]{1L, 2L}, 2);

        assertEquals(false, redis.opsForValue().getBit(soldBmKey, 0));
        assertEquals(true, redis.opsForValue().getBit(availBmKey, 0));
        assertEquals(true, redis.opsForValue().getBit(availBmKey, 1));
        assertEquals("20", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));
    }

    @Test
    @DisplayName("退款：sold 位为 0 时跳过，不凭空补余票")
    void refundSkippedWhenSeatNotInSold() {
        execute(4, new long[]{1L}, 1);

        assertEquals("18", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));
        assertEquals(false, redis.opsForValue().getBit(availBmKey, 0));
    }

    @Test
    @DisplayName("orderNumber 缺失：直接返回 0，不做任何变更")
    void orderNumberRequired() {
        Object result = eval(3, new long[]{1L}, 1, "");

        assertEquals(0L, ((Number) result).longValue());
        assertEquals(false, redis.opsForValue().getBit(soldBmKey, 0));
        assertEquals("18", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));
    }
}
