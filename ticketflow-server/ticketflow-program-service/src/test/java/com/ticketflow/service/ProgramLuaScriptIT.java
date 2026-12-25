package com.ticketflow.service;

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
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * program-service 两个 Lua 脚本的行为测试（Testcontainers Redis，直接 eval）。
 * <p>
 * 为什么必须有这一层：这两个脚本承载了「余票扣减 + 座位三区迁移 + 锁座归属」的全部并发正确性，
 * 而 {@code mvn test} 里它们一行都没被执行过——单测把 {@code ProgramCacheCreateOrderOperate}
 * 整个 mock 掉了，脚本写错（哪怕是 local 作用域这种语法上完全合法的问题）编译器不会报错，
 * 只有真跑一次 Redis 才会暴露。{@code programDataCreateOrderResolution.lua} 曾经就是这样把
 * {@code no_sold_hash_by_category} 声明在 {@code if (type == 1)} 里、在块外读成 nil，
 * 表现为「余票已扣、座位没迁移」后 {@code HDEL nil} 抛错，下单在扣完余票之后失败。
 * <p>
 * 断言直接看 Redis 里的最终状态（余票/三区 hash/owner/流水/版本号），不看 Java 侧返回值，
 * 因为脚本是事实源。运行：{@code mvn verify}（failsafe 触发 {@code *IT}）。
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

    private String noSoldKey;
    private String lockKey;
    private String soldKey;
    private String remainKey;
    private String ownerKey;
    private String recordKey;
    private String accountCountKey;
    private String versionKey;
    private String versionKeyTemplate;
    private String programVersionKey;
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
        noSoldKey = PREFIX + "no_sold:" + PROGRAM_ID + ":" + TICKET_CATEGORY_ID;
        lockKey = PREFIX + "lock:" + PROGRAM_ID + ":" + TICKET_CATEGORY_ID;
        soldKey = PREFIX + "sold:" + PROGRAM_ID + ":" + TICKET_CATEGORY_ID;
        remainKey = PREFIX + "remain:" + PROGRAM_ID + ":" + TICKET_CATEGORY_ID;
        ownerKey = PREFIX + "owner:" + PROGRAM_ID;
        recordKey = PREFIX + "record:" + PROGRAM_ID;
        accountCountKey = PREFIX + "account_count:5001:" + PROGRAM_ID;
        // 脚本按模板自增（节目级 + 票档级），所以 ARGV 里传的是带 %s 的模板
        versionKeyTemplate = PREFIX + "version:%s:%s";
        versionKey = PREFIX + "version:" + PROGRAM_ID + ":" + TICKET_CATEGORY_ID;
        programVersionKey = PREFIX + "version:" + PROGRAM_ID + ":all";
        availBmKey = PREFIX + "avail_bm:" + PROGRAM_ID + ":" + TICKET_CATEGORY_ID;
        soldBmKey = PREFIX + "sold_bm:" + PROGRAM_ID + ":" + TICKET_CATEGORY_ID;
        ownerCatKey = PREFIX + "owner_cat:" + PROGRAM_ID + ":" + TICKET_CATEGORY_ID;
        availBmTemplate = PREFIX + "avail_bm:%s:%s";
        soldBmTemplate = PREFIX + "sold_bm:%s:%s";
        ownerCatTemplate = PREFIX + "owner_cat:%s:%s";

        redis.getConnectionFactory().getConnection().serverCommands().flushAll();

        // 余票 20，两个未售座位（1-1 / 1-2）
        redis.opsForHash().put(remainKey, TICKET_CATEGORY_ID, "20");
        redis.opsForHash().put(noSoldKey, "1", seatJson(1L, 1, 1, 199, 1));
        redis.opsForHash().put(noSoldKey, "2", seatJson(2L, 1, 2, 199, 1));
        redis.opsForValue().set(accountCountKey, "0");
        // 位图为权威座位状态：两个座位 denseIdx 0/1 均可售
        redis.opsForValue().setBit(availBmKey, 0, true);
        redis.opsForValue().setBit(availBmKey, 1, true);
    }

    // ==================== programDataCreateOrderResolution.lua ====================

    @Test
    @DisplayName("锁座成功：余票扣减、座位迁到锁定区、owner/流水/版本号全部落地")
    void createOrderSuccess() {
        String result = createOrder(new long[]{1L, 2L}, 2, 5, "199");

        assertEquals(0, code(result), "脚本应返回成功码，实际: " + result);

        // 余票 20 - 2 = 18
        assertEquals("18", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));
        // 座位从未售迁到锁定，且不能同时存在于两个集合
        assertNull(redis.opsForHash().get(noSoldKey, "1"));
        assertNull(redis.opsForHash().get(noSoldKey, "2"));
        assertNotNull(redis.opsForHash().get(lockKey, "1"));
        assertNotNull(redis.opsForHash().get(lockKey, "2"));
        JSONObject locked = JSON.parseObject(
                (String) redis.opsForHash().get(lockKey, "1"));
        assertEquals(2, locked.getIntValue("sellStatus"), "锁定区座位状态必须是 2(LOCK)");
        assertEquals("1", locked.getString("id"), "座位 id 必须保持字符串，不能被 cjson 退化成 number");
        // 位图权威状态：avail bit 0/1 清零、owner 归属写入 denseIdx
        assertEquals(false, redis.opsForValue().getBit(availBmKey, 0));
        assertEquals(false, redis.opsForValue().getBit(availBmKey, 1));
        assertEquals(ORDER_NUMBER, redis.opsForHash().get(ownerCatKey, "0"));
        assertEquals(ORDER_NUMBER, redis.opsForHash().get(ownerCatKey, "1"));
        // owner 与流水
        assertEquals(ORDER_NUMBER, redis.opsForHash().get(ownerKey, "1"));
        assertEquals(ORDER_NUMBER, redis.opsForHash().get(ownerKey, "2"));
        assertNotNull(redis.opsForHash().get(recordKey, IDENTIFIER_ID));
        // 版本号自增（选座页增量拉取的依据）：节目级 + 票档级各一份
        assertEquals("1", redis.opsForValue().get(programVersionKey));
        assertEquals("1", redis.opsForValue().get(versionKey));
        // 返回体里带上锁定后的座位
        assertTrue(result.contains("purchaseSeatList"), "返回体应包含 purchaseSeatList");
    }

    @Test
    @DisplayName("同一票档在请求里出现两次：合并成一条扣减，不重复扣库存")
    void duplicateTicketCategoryAggregated() {
        // 同一票档拆成两条各 1 张：旧实现会扣两次库存并生成两条同票档流水
        JSONArray ticketCountList = new JSONArray();
        ticketCountList.add(ticketCount(1));
        ticketCountList.add(ticketCount(1));

        String result = evalCreateOrder(ticketCountList, seatPayload(new long[]{1L, 2L}), 2);

        assertEquals(0, code(result), "脚本应返回成功码，实际: " + result);
        assertEquals("18", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID),
                "两条同票档请求应合并为 2 张，余票只能减 2");
        JSONObject record = JSON.parseObject((String) redis.opsForHash().get(recordKey, IDENTIFIER_ID));
        assertEquals(1, record.getJSONArray("ticketCategoryRecordList").size(),
                "同一票档只能生成一条流水记录");
    }

    @Test
    @DisplayName("座位已在锁定区：返回 SEAT_LOCK，不扣库存、不动任何数据")
    void seatAlreadyLocked() {
        redis.opsForHash().delete(noSoldKey, "1");
        redis.opsForHash().put(lockKey, "1", seatJson(1L, 1, 1, 199, 2));
        redis.opsForValue().setBit(availBmKey, 0, false);

        String result = createOrder(new long[]{1L}, 1, 5, "199");

        assertEquals(BaseCode.SEAT_LOCK.getCode(), code(result));
        assertEquals("20", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID), "校验失败不能扣余票");
        assertNull(redis.opsForHash().get(ownerKey, "1"), "校验失败不能写 owner");
    }

    @Test
    @DisplayName("座位已在已售区：返回 SEAT_SOLD")
    void seatAlreadySold() {
        redis.opsForHash().delete(noSoldKey, "1");
        redis.opsForHash().put(soldKey, "1", seatJson(1L, 1, 1, 199, 3));
        redis.opsForValue().setBit(availBmKey, 0, false);
        redis.opsForValue().setBit(soldBmKey, 0, true);

        assertEquals(BaseCode.SEAT_SOLD.getCode(), code(createOrder(new long[]{1L}, 1, 5, "199")));
    }

    @Test
    @DisplayName("座位三区都不存在：返回 SEAT_NOT_EXIST，不是 CACHE_NOT_READY")
    void seatNotExist() {
        redis.opsForHash().delete(noSoldKey, "1");

        assertEquals(BaseCode.SEAT_NOT_EXIST.getCode(), code(createOrder(new long[]{1L}, 1, 5, "199")));
    }

    @Test
    @DisplayName("三个座位 hash 整段缺失：返回 CACHE_NOT_READY 让调用方重建缓存")
    void seatCacheMissing() {
        redis.delete(Arrays.asList(noSoldKey, lockKey, soldKey));

        assertEquals(BaseCode.CACHE_NOT_READY.getCode(), code(createOrder(new long[]{1L}, 1, 5, "199")));
    }

    @Test
    @DisplayName("余票不足：返回 TICKET_REMAIN_NUMBER_NOT_SUFFICIENT，座位不动")
    void remainNotSufficient() {
        String result = createOrder(new long[]{1L, 2L}, 2, 5, "199", 1);

        assertEquals(BaseCode.TICKET_REMAIN_NUMBER_NOT_SUFFICIENT.getCode(), code(result));
        assertNotNull(redis.opsForHash().get(noSoldKey, "1"), "失败时座位必须留在未售区");
        assertEquals("1", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));
    }

    @Test
    @DisplayName("请求内重复座位：返回 SEAT_DUPLICATE")
    void duplicateSeat() {
        assertEquals(BaseCode.SEAT_DUPLICATE.getCode(), code(createOrder(new long[]{1L, 1L}, 2, 5, "199")));
    }

    @Test
    @DisplayName("请求价格与缓存价格不一致：返回 40008")
    void priceMismatch() {
        assertEquals(BaseCode.PRICE_ERROR.getCode(), code(createOrder(new long[]{1L}, 1, 5, "198")));
    }

    @Test
    @DisplayName("限购超限：返回 PER_ACCOUNT_PURCHASE_COUNT_OVER_LIMIT")
    void perAccountLimitExceeded() {
        redis.opsForValue().set(accountCountKey, "4");

        // 限购 5，历史 4 + 本次 2 = 6 > 5
        assertEquals(BaseCode.PER_ACCOUNT_PURCHASE_COUNT_OVER_LIMIT.getCode(), code(createOrder(new long[]{1L, 2L}, 2, 5, "199")));
    }

    @Test
    @DisplayName("限购计数 key 缺失：返回 CACHE_NOT_READY，不降级成 0 历史订单")
    void perAccountLimitKeyMissing() {
        redis.delete(accountCountKey);

        assertEquals(BaseCode.CACHE_NOT_READY.getCode(), code(createOrder(new long[]{1L}, 1, 5, "199")),
                "限购计数缺失必须 fail-closed，否则缓存抖动就能绕过限购");
    }

    @Test
    @DisplayName("限购通过后计数原子累加")
    void perAccountCountIncremented() {
        String result = createOrder(new long[]{1L, 2L}, 2, 5, "199");

        assertEquals(0, code(result));
        assertEquals("2", redis.opsForValue().get(accountCountKey));
    }

    @Test
    @DisplayName("orderNumber 为空：返回 ORDER_LOCK_STATE_CONFLICT，不做任何变更")
    void orderNumberRequired() {
        JSONArray ticketCountList = new JSONArray();
        ticketCountList.add(ticketCount(1));
        List<String> keys = baseKeys();
        String[] args = baseArgs(ticketCountList, seatPayload(new long[]{1L}), 0, 1);
        args[7] = "";

        assertEquals(BaseCode.ORDER_LOCK_STATE_CONFLICT.getCode(), code(redis.execute(createOrderScript, keys, (Object[]) args)));
        assertEquals("20", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));
    }

    // ==================== programDataResolution.lua（取消回滚） ====================

    @Test
    @DisplayName("取消回滚：owner 匹配时座位回到未售区，余票按实际迁移数回补")
    void rollbackByOwnerSuccess() {
        assertEquals(0, code(createOrder(new long[]{1L, 2L}, 2, 5, "199")));
        assertEquals("18", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));

        rollback(new long[]{1L, 2L});

        assertEquals("20", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID), "余票应回到 20");
        assertNotNull(redis.opsForHash().get(noSoldKey, "1"));
        assertNotNull(redis.opsForHash().get(noSoldKey, "2"));
        assertNull(redis.opsForHash().get(lockKey, "1"), "锁定区必须清空");
        assertNull(redis.opsForHash().get(ownerKey, "1"), "owner 必须清空");
    }

    @Test
    @DisplayName("取消回滚：owner 不匹配（座位已被新订单占用）时完全跳过，不放别人的锁")
    void rollbackSkippedWhenOwnerMismatch() {
        assertEquals(0, code(createOrder(new long[]{1L}, 1, 5, "199")));
        // 模拟座位已被另一笔订单接管
        redis.opsForHash().put(ownerKey, "1", "800000000000000999");

        rollback(new long[]{1L});

        assertEquals("19", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID),
                "不是自己的座位不能回补余票");
        assertNotNull(redis.opsForHash().get(lockKey, "1"), "别人的锁不能被释放");
        assertEquals("800000000000000999", redis.opsForHash().get(ownerKey, "1"));
    }

    @Test
    @DisplayName("取消回滚重复执行：第二次是空操作（幂等）")
    void rollbackIdempotent() {
        assertEquals(0, code(createOrder(new long[]{1L}, 1, 5, "199")));
        rollback(new long[]{1L});
        rollback(new long[]{1L});

        assertEquals("20", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID),
                "重复回滚不能把余票补成 21");
    }

    @Test
    @DisplayName("票数为 0 或负数：返回 40006，且不产生任何写入")
    void nonPositiveCountRejected() {
        JSONArray zeroList = new JSONArray();
        JSONObject zero = new JSONObject();
        zero.put("ticketCategoryId", Long.parseLong(TICKET_CATEGORY_ID));
        zero.put("ticketCount", 0);
        zero.put("programTicketRemainNumberHashKey", remainKey);
        zero.put("seatLockHashKey", lockKey);
        zeroList.add(zero);

        String result = evalCreateOrder(zeroList, new JSONArray(), 5);

        assertEquals(BaseCode.TICKET_COUNT_NOT_EXIST.getCode(), code(result), "count<=0 必须被脚本拦住，否则 hincrby 会把库存加成 21；实际: " + result);
        assertEquals("20", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));
        assertNotNull(redis.opsForHash().get(noSoldKey, "1"), "校验失败不能迁移座位");
    }

    @Test
    @DisplayName("余票 hash 整段缺失但锁定区仍有座位：返回 CACHE_NOT_READY 让调用方重建，而不是 TICKET_CATEGORY_NOT_EXIST")
    void remainHashMissingWithLockedSeatsReturnsCacheNotReady() {
        redis.delete(remainKey);
        redis.opsForHash().put(lockKey, "9", seatJson(9L, 1, 9, 199, 2));

        String result = createOrder(new long[]{1L}, 1, 5, "199");

        assertEquals(BaseCode.CACHE_NOT_READY.getCode(), code(result),
                "锁定区还有座位时余票 hash 缺失属于缓存重建窗口，必须按 CACHE_NOT_READY 让调用方重建；实际: " + result);
    }

    @Test
    @DisplayName("回滚时调用方只传降级座位 JSON：写回未售区仍保留价格与排号")
    void rollbackKeepsOriginalSeatJsonFromLockHash() {
        assertEquals(0, code(createOrder(new long[]{1L}, 1, 5, "199")));
        String lockedJson = (String) redis.opsForHash().get(lockKey, "1");
        assertNotNull(lockedJson);

        // 模拟孤儿回收：调用方只给 id + 票档，没有 price/rowCode/colCode
        JSONObject degraded = new JSONObject();
        degraded.put("id", "1");
        degraded.put("programId", String.valueOf(PROGRAM_ID));
        degraded.put("ticketCategoryId", TICKET_CATEGORY_ID);
        degraded.put("sellStatus", 1);

        List<String> keys = new ArrayList<>();
        keys.add("2");
        keys.add(PREFIX + "owner:%s");
        keys.add(String.valueOf(PROGRAM_ID));

        JSONArray categoryList = new JSONArray();
        JSONObject category = new JSONObject();
        category.put("programTicketRemainNumberHashKey", remainKey);
        category.put("ticketCategoryId", TICKET_CATEGORY_ID);
        category.put("count", 1);
        categoryList.add(category);

        JSONArray addSeatArray = new JSONArray();
        JSONObject addSeat = new JSONObject();
        addSeat.put("seatHashKeyAdd", noSoldKey);
        addSeat.put("lockHashKey", lockKey);
        List<String> seatDataList = new ArrayList<>();
        seatDataList.add("1");
        seatDataList.add(degraded.toJSONString());
        addSeat.put("seatDataList", seatDataList);
        addSeatArray.add(addSeat);

        String[] args = new String[]{
                categoryList.toJSONString(), new JSONArray().toJSONString(), addSeatArray.toJSONString(),
                "1800", ORDER_NUMBER, versionKeyTemplate
        };
        Long migrated = redis.execute(rollbackScript, keys, (Object[]) args);

        assertEquals(1L, migrated, "回滚应报告实际迁移座位数");
        JSONObject back = JSON.parseObject((String) redis.opsForHash().get(noSoldKey, "1"));
        assertEquals(199, back.getIntValue("price"), "写回未售区的座位必须保留价格，否则选座页会 NPE");
        assertNotNull(back.getString("rowCode"), "写回未 Sold 区的座位必须保留排号");
    }

    @Test
    @DisplayName("回滚一个座位都没迁移时返回 0，供调用方区分「跳过」与「成功」")
    void rollbackReportsZeroWhenNothingMigrated() {
        // 未下单，owner 为空：所有座位都会被跳过
        List<String> keys = new ArrayList<>();
        keys.add("2");
        keys.add(PREFIX + "owner:%s");
        keys.add(String.valueOf(PROGRAM_ID));

        JSONArray categoryList = new JSONArray();
        JSONObject category = new JSONObject();
        category.put("programTicketRemainNumberHashKey", remainKey);
        category.put("ticketCategoryId", TICKET_CATEGORY_ID);
        category.put("count", 1);
        categoryList.add(category);

        JSONArray addSeatArray = new JSONArray();
        JSONObject addSeat = new JSONObject();
        addSeat.put("seatHashKeyAdd", noSoldKey);
        addSeat.put("lockHashKey", lockKey);
        List<String> seatDataList = new ArrayList<>();
        seatDataList.add("1");
        seatDataList.add(seatJson(1L, 1, 1, 199, 2));
        addSeat.put("seatDataList", seatDataList);
        addSeatArray.add(addSeat);

        String[] args = new String[]{
                categoryList.toJSONString(), new JSONArray().toJSONString(), addSeatArray.toJSONString(),
                "1800", ORDER_NUMBER, versionKeyTemplate
        };
        Long migrated = redis.execute(rollbackScript, keys, (Object[]) args);

        assertEquals(0L, migrated, "没有任何座位属于本单时必须返回 0，而不是 1");
        assertEquals("20", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID), "跳过时不得回补余票");
    }
    @Test
    @DisplayName("自动配座位图段扫描：4 连空座买 2 张贴左端分配，avail 位清零并写 owner")
    void autoModeBitsetSegmentScanPicksLeftEdge() {
        // 4 连空座（denseIdx 0..3 全部可售）
        redis.opsForHash().put(noSoldKey, "3", seatJson(3L, 1, 3, 199, 1));
        redis.opsForHash().put(noSoldKey, "4", seatJson(4L, 1, 4, 199, 1));
        redis.opsForValue().setBit(availBmKey, 2, true);
        redis.opsForValue().setBit(availBmKey, 3, true);

        JSONArray ticketCountList = new JSONArray();
        ticketCountList.add(ticketCount(2));
        JSONArray catalog = new JSONArray();
        for (long seatId = 1; seatId <= 4; seatId++) {
            JSONObject seat = new JSONObject();
            seat.put("id", String.valueOf(seatId));
            seat.put("denseIdx", seatId - 1);
            seat.put("ticketCategoryId", TICKET_CATEGORY_ID);
            seat.put("price", new java.math.BigDecimal("199"));
            catalog.add(seat);
        }
        JSONObject seatData = new JSONObject();
        seatData.put("seatNoSoldHashKey", noSoldKey);
        seatData.put("seatLockHashKey", lockKey);
        seatData.put("seatSoldHashKey", soldKey);
        seatData.put("seatDataList", catalog.toJSONString());
        seatData.put("autoMode", true);
        seatData.put("autoCount", 2);
        seatData.put("ticketCategoryId", TICKET_CATEGORY_ID);
        seatData.put("segments", "4|0:4");
        JSONArray seatPayload = new JSONArray();
        seatPayload.add(seatData);

        List<String> keys = baseKeys();
        String[] args = baseArgs(ticketCountList, seatPayload, 2, 5);
        String result = redis.execute(createOrderScript, keys, (Object[]) args);

        assertEquals(0, code(result), "自动配座应成功，实际: " + result);
        assertEquals(false, redis.opsForValue().getBit(availBmKey, 0));
        assertEquals(false, redis.opsForValue().getBit(availBmKey, 1));
        assertEquals(true, redis.opsForValue().getBit(availBmKey, 2), "剩余 2 连座应保持可售");
        assertEquals(true, redis.opsForValue().getBit(availBmKey, 3));
        assertEquals(ORDER_NUMBER, redis.opsForHash().get(ownerCatKey, "0"));
        assertEquals(ORDER_NUMBER, redis.opsForHash().get(ownerCatKey, "1"));
        assertEquals("18", redis.opsForHash().get(remainKey, TICKET_CATEGORY_ID));
    }

    // ==================== 辅助 ====================

    /** 标准成功路径：余票 20、限购 5、历史计数 0。 */
    private String createOrder(long[] seatIds, int seatCount, int perAccountLimit, String price) {
        JSONArray ticketCountList = new JSONArray();
        ticketCountList.add(ticketCount(seatCount));
        return evalCreateOrder(ticketCountList, seatPayload(seatIds, price), perAccountLimit);
    }

    private String createOrder(long[] seatIds, int seatCount, int perAccountLimit, String price, int remain) {
        redis.opsForHash().put(remainKey, TICKET_CATEGORY_ID, String.valueOf(remain));
        return createOrder(seatIds, seatCount, perAccountLimit, price);
    }

    private String evalCreateOrder(JSONArray ticketCountList, JSONArray seatPayload, int perAccountLimit) {
        List<String> keys = baseKeys();
        // ARGV[5] 是「本次购买数量」，限购校验和计数累加都靠它。
        // 真实调用方传的是座位数（ProgramOrderCacheService 的 currentPurchaseCount），
        // 测试里传 0 会让限购永远通过、计数永远是 0。
        int purchaseCount = ticketCountList.stream()
                .mapToInt(item -> ((JSONObject) item).getIntValue("ticketCount"))
                .sum();
        String[] args = baseArgs(ticketCountList, seatPayload, purchaseCount, perAccountLimit);
        return redis.execute(createOrderScript, keys, (Object[]) args);
    }

    private List<String> baseKeys() {
        List<String> keys = new ArrayList<>();
        keys.add("1");
        keys.add(noSoldKey);
        keys.add(lockKey);
        keys.add(String.valueOf(PROGRAM_ID));
        keys.add(PREFIX + "record:%s");
        keys.add(IDENTIFIER_ID);
        keys.add("reduce");
        keys.add(accountCountKey);
        keys.add(PREFIX + "owner:%s");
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

    private JSONObject ticketCount(int count) {
        JSONObject item = new JSONObject();
        item.put("programTicketRemainNumberHashKey", remainKey);
        item.put("seatLockHashKey", lockKey);
        item.put("ticketCategoryId", TICKET_CATEGORY_ID);
        item.put("ticketCount", count);
        return item;
    }

    private JSONArray seatPayload(long[] seatIds) {
        return seatPayload(seatIds, "199");
    }

    private JSONArray seatPayload(long[] seatIds, String price) {
        JSONArray seatDataList = new JSONArray();
        for (long seatId : seatIds) {
            JSONObject seat = new JSONObject();
            seat.put("id", String.valueOf(seatId));
            seat.put("denseIdx", seatId - 1);
            seat.put("ticketCategoryId", TICKET_CATEGORY_ID);
            seat.put("ticketUserId", "5001");
            seat.put("price", new java.math.BigDecimal(price));
            seatDataList.add(seat);
        }
        JSONObject seatData = new JSONObject();
        seatData.put("seatNoSoldHashKey", noSoldKey);
        seatData.put("seatLockHashKey", lockKey);
        seatData.put("seatSoldHashKey", soldKey);
        seatData.put("seatDataList", seatDataList.toJSONString());
        JSONArray payload = new JSONArray();
        payload.add(seatData);
        return payload;
    }

    private void rollback(long[] seatIds) {
        JSONArray ticketCategoryList = new JSONArray();
        JSONObject increase = new JSONObject();
        increase.put("programTicketRemainNumberHashKey", remainKey);
        increase.put("ticketCategoryId", TICKET_CATEGORY_ID);
        increase.put("count", seatIds.length);
        ticketCategoryList.add(increase);

        JSONArray delSeatList = new JSONArray();
        JSONObject delSeat = new JSONObject();
        delSeat.put("seatHashKeyDel", lockKey);
        List<String> delIds = new ArrayList<>();
        for (long seatId : seatIds) {
            delIds.add(String.valueOf(seatId));
        }
        delSeat.put("seatIdList", delIds);
        delSeatList.add(delSeat);

        JSONArray addSeatList = new JSONArray();
        JSONObject addSeat = new JSONObject();
        addSeat.put("seatHashKeyAdd", noSoldKey);
        addSeat.put("lockHashKey", lockKey);
        List<String> seatDataList = new ArrayList<>();
        for (long seatId : seatIds) {
            seatDataList.add(String.valueOf(seatId));
            seatDataList.add(seatJson(seatId, 1, (int) seatId, 199, 1));
        }
        addSeat.put("seatDataList", seatDataList);
        addSeatList.add(addSeat);

        List<String> keys = new ArrayList<>();
        keys.add("2");
        keys.add(PREFIX + "owner:%s");
        keys.add(String.valueOf(PROGRAM_ID));

        String[] args = new String[6];
        args[0] = ticketCategoryList.toJSONString();
        args[1] = delSeatList.toJSONString();
        args[2] = addSeatList.toJSONString();
        args[3] = "1800";
        args[4] = ORDER_NUMBER;
        args[5] = versionKeyTemplate;
        redis.execute(rollbackScript, keys, (Object[]) args);
    }

    private static String seatJson(long id, int rowCode, int colCode, int price, int sellStatus) {
        JSONObject seat = new JSONObject();
        seat.put("id", String.valueOf(id));
        seat.put("programId", String.valueOf(PROGRAM_ID));
        seat.put("ticketCategoryId", TICKET_CATEGORY_ID);
        seat.put("rowCode", rowCode);
        seat.put("colCode", colCode);
        seat.put("price", new java.math.BigDecimal(price));
        seat.put("sellStatus", sellStatus);
        return seat.toJSONString();
    }

    private static int code(String result) {
        assertNotNull(result, "脚本返回体不能为 null");
        return JSON.parseObject(result).getIntValue("code");
    }
}