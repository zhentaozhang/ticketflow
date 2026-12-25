package com.ticketflow.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * OrderProgramDataResolution.lua 的行为测试（Testcontainers Redis，直接 eval）。
 * <p>
 * 这个脚本是「支付/取消/退款」三条收敛路径的唯一实现，也是 owner 校验与余票回补的
 * 全部并发正确性所在。{@code mvn test} 里它从来没被执行过：单测把
 * {@code OrderProgramCacheRollbackOperate} mock 掉，只断言了传给脚本的 JSON 形状，
 * 脚本本身写错（比如 owner 判断方向反了、余票按请求数而不是实际迁移数回补）不会有人发现。
 * <p>
 * 断言只看 Redis 最终状态，不看返回值。运行：{@code mvn verify}。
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

    private String noSoldKey;
    private String lockKey;
    private String soldKey;
    private String remainKey;
    private String ownerKey;
    private String recordKey;
    private String versionKeyTemplate;
    private String availBmKey;
    private String soldBmKey;
    private String ownerCatKey;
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
        noSoldKey = PREFIX + "no_sold:" + PROGRAM_ID + ":" + TICKET_CATEGORY_ID;
        lockKey = PREFIX + "lock:" + PROGRAM_ID + ":" + TICKET_CATEGORY_ID;
        soldKey = PREFIX + "sold:" + PROGRAM_ID + ":" + TICKET_CATEGORY_ID;
        remainKey = PREFIX + "remain:" + PROGRAM_ID + ":" + TICKET_CATEGORY_ID;
        ownerKey = PREFIX + "owner:" + PROGRAM_ID;
        recordKey = PREFIX + "record:" + PROGRAM_ID;
        versionKeyTemplate = PREFIX + "version:%s:%s";
        availBmKey = PREFIX + "avail_bm:" + PROGRAM_ID + ":" + TICKET_CATEGORY_ID;
        soldBmKey = PREFIX + "sold_bm:" + PROGRAM_ID + ":" + TICKET_CATEGORY_ID;
        ownerCatKey = PREFIX + "owner_cat:" + PROGRAM_ID + ":" + TICKET_CATEGORY_ID;
        availBmTemplate = PREFIX + "avail_bm:%s:%s";
        soldBmTemplate = PREFIX + "sold_bm:%s:%s";
        ownerCatTemplate = PREFIX + "owner_cat:%s:%s";

        redis.getConnectionFactory().getConnection().serverCommands().flushAll();

        // 座位 1/2 已被本单锁定（owner 指向本单），余票 18（下单时扣掉了 2 张）
        redis.opsForHash().put(remainKey, TICKET_CATEGORY_ID, "18");
        redis.opsForHash().put(lockKey, "1", seatJson(1L, 2));
        redis.opsForHash().put(lockKey, "2", seatJson(2L, 2));
        redis.opsForHash().put(ownerKey, "1", ORDER_NUMBER);
        redis.opsForHash().put(ownerKey, "2", ORDER_NUMBER);
        // 位图权威状态：座位 1/2（denseIdx 0/1）处于锁定（avail=0），owner 归属本单
        redis.opsForValue().setBit(availBmKey, 0, false);
        redis.opsForValue().setBit(availBmKey, 1, false);
        redis.opsForHash().put(ownerCatKey, "0", ORDER_NUMBER);
        redis.opsForHash().put(ownerCatKey, "1", ORDER_NUMBER);
    }

    // ==================== 支付 ====================

    @Test
    @DisplayName("支付：座位从锁定区迁到已售区，余票不变，owner 清空")
    void payMovesSeatsToSold() {
        execute(3, new long[]{1L, 2L}, 2);

        assertNull(redis.opsForHash().get(lockKey, "1"), "锁定区必须清空");
        assertNotNull(redis.opsForHash().get(soldKey, "1"), "座位必须进已售区");
        assertEquals("18", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID),
                "支付不能改变余票（下单时已经扣过）");
        assertNull(redis.opsForHash().get(ownerKey, "1"), "支付后 owner 必须清空");
        assertEquals(true, redis.opsForValue().getBit(soldBmKey, 0), "支付后位图 sold bit 必须置 1");
        assertEquals(false, redis.opsForValue().getBit(availBmKey, 0));
        assertNull(redis.opsForHash().get(ownerCatKey, "0"), "支付后票档 owner 必须清空");
        // 版本号自增：节目级 + 票档级
        assertEquals("1", redis.opsForValue().get(PREFIX + "version:" + PROGRAM_ID + ":all"));
        assertEquals("1", redis.opsForValue().get(PREFIX + "version:" + PROGRAM_ID + ":" + TICKET_CATEGORY_ID));
        // 流水
        JSONObject record = JSON.parseObject((String) redis.opsForHash().get(recordKey, IDENTIFIER_ID));
        assertNotNull(record, "必须写支付流水");
    }

    @Test
    @DisplayName("支付：owner 不属于本单时跳过，不改别人的座位")
    void paySkippedWhenOwnerMismatch() {
        redis.opsForHash().put(ownerKey, "1", "800000000000000999");
        redis.opsForHash().put(ownerCatKey, "0", "800000000000000999");

        execute(3, new long[]{1L}, 1);

        assertNotNull(redis.opsForHash().get(lockKey, "1"), "别人的锁不能被释放");
        assertNull(redis.opsForHash().get(soldKey, "1"), "不能把别人的座位标成已售");
        assertEquals("800000000000000999", redis.opsForHash().get(ownerKey, "1"));
    }

    @Test
    @DisplayName("支付重复执行：第二次是空操作，不会重复写座位")
    void payIdempotent() {
        execute(3, new long[]{1L}, 1);
        execute(3, new long[]{1L}, 1);

        assertEquals("18", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));
        assertNotNull(redis.opsForHash().get(soldKey, "1"));
    }

    // ==================== 取消 ====================

    @Test
    @DisplayName("取消：座位回到未售区，余票按实际迁移数回补")
    void cancelRestoresRemain() {
        execute(2, new long[]{1L, 2L}, 2);

        assertNotNull(redis.opsForHash().get(noSoldKey, "1"));
        assertNotNull(redis.opsForHash().get(noSoldKey, "2"));
        assertNull(redis.opsForHash().get(lockKey, "1"));
        assertEquals("20", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID), "18 + 2 = 20");
        assertEquals(true, redis.opsForValue().getBit(availBmKey, 0), "取消后 avail bit 恢复 1");
        assertEquals(false, redis.opsForValue().getBit(soldBmKey, 0));
        assertNull(redis.opsForHash().get(ownerCatKey, "0"));
    }

    @Test
    @DisplayName("取消：请求里 count 写错也不影响——余票只按实际迁移的座位数回补")
    void cancelUsesActualMovedCountNotRequestedCount() {
        // 请求里写 count=5，实际只迁移 1 个座位
        execute(2, new long[]{1L}, 5);

        assertEquals("19", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID),
                "必须按真实迁移数（1）回补，不能按请求里的 5");
    }

    @Test
    @DisplayName("取消：owner 不匹配时既不放锁也不补余票")
    void cancelSkippedWhenOwnerMismatch() {
        redis.opsForHash().put(ownerKey, "1", "800000000000000999");
        redis.opsForHash().put(ownerCatKey, "0", "800000000000000999");

        execute(2, new long[]{1L}, 1);

        assertEquals("18", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));
        assertNotNull(redis.opsForHash().get(lockKey, "1"));
    }

    // ==================== 退款 ====================

    @Test
    @DisplayName("退款：从已售区回到未售区，余票回补，owner 残留也不影响（已售无 owner）")
    void refundMovesSoldBackToNoSold() {
        // 先支付：座位进已售区、owner 清空
        execute(3, new long[]{1L, 2L}, 2);
        assertEquals("18", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));

        execute(4, new long[]{1L, 2L}, 2);

        assertNull(redis.opsForHash().get(soldKey, "1"), "已售区必须清空");
        assertNotNull(redis.opsForHash().get(noSoldKey, "1"), "座位必须回到未售区");
        assertEquals("20", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID), "退款要补回余票");
        assertEquals(false, redis.opsForValue().getBit(soldBmKey, 0), "退款后 sold bit 清零");
        assertEquals(true, redis.opsForValue().getBit(availBmKey, 0), "退款后 avail bit 恢复 1");
    }

    @Test
    @DisplayName("退款：已售区没有该座位时跳过（不是本单卖出的）")
    void refundSkippedWhenSeatNotInSold() {
        execute(4, new long[]{1L}, 1);

        assertEquals("18", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID),
                "座位不在已售区，不能凭空补余票");
        assertNotNull(redis.opsForHash().get(lockKey, "1"), "锁定区也不该被动");
    }

    // ==================== 边界 ====================

    @Test
    @DisplayName("orderNumber 缺失：直接返回 0，不做任何变更")
    void orderNumberRequired() {
        Object result = eval(3, new long[]{1L}, 1, "");

        assertEquals(0L, ((Number) result).longValue());
        assertNotNull(redis.opsForHash().get(lockKey, "1"));
        assertEquals("18", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));
    }

    // ==================== 辅助 ====================

    private void execute(int operateStatus, long[] seatIds, int requestedCount) {
        eval(operateStatus, seatIds, requestedCount, ORDER_NUMBER);
    }

    private Object eval(int operateStatus, long[] seatIds, int requestedCount, String orderNumber) {
        boolean refund = operateStatus == 4;
        // 源区：支付/取消从 LOCK 取，退款从 SOLD 取；目标区：支付进 SOLD，取消/退款回 NO_SOLD。
        String sourceKey = refund ? soldKey : lockKey;
        String targetKey = operateStatus == 3 ? soldKey : noSoldKey;

        JSONArray addSeatDataList = new JSONArray();
        JSONObject addSeatData = new JSONObject();
        addSeatData.put("seatHashKeyAdd", targetKey);
        addSeatData.put("lockHashKey", sourceKey);
        List<String> seatDataList = new ArrayList<>();
        for (long seatId : seatIds) {
            seatDataList.add(String.valueOf(seatId));
            // 座位 JSON 里的 sellStatus 是「迁移后的目标状态」：支付=3(已售)，取消/退款=1(未售)。
            // 脚本把它直接写进目标区的座位体，所以这里必须与目标区语义一致。
            seatDataList.add(seatJson(seatId, operateStatus == 3 ? 3 : 1));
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
        keys.add(operateStatus == 2 || refund ? "increase" : "changeStatus");
        keys.add(PREFIX + "owner:%s");

        String[] args = new String[11];
        args[0] = new JSONArray().toJSONString();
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

    private static String seatJson(long id, int sellStatus) {
        JSONObject seat = new JSONObject();
        seat.put("id", String.valueOf(id));
        seat.put("programId", String.valueOf(PROGRAM_ID));
        seat.put("ticketCategoryId", TICKET_CATEGORY_ID);
        seat.put("rowCode", 1);
        seat.put("colCode", (int) id);
        seat.put("price", new java.math.BigDecimal("199"));
        seat.put("sellStatus", sellStatus);
        seat.put("denseIdx", id - 1);
        return seat.toJSONString();
    }
}