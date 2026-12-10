package com.ticketflow.service;

import com.ticketflow.cache.OrderProgramCacheRollbackOperate;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.ticketflow.client.ProgramClient;
import com.ticketflow.common.ApiResponse;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.core.SpringUtil;
import com.ticketflow.domain.OrderCreateMq;
import com.ticketflow.dto.OrderTicketUserCreateDto;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.ProgramOrderVersion;
import com.ticketflow.enums.RecordType;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.mapper.OrderMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.vo.SeatVo;
import com.ticketflow.vo.SeatSellStatusVo;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.data.redis.core.script.RedisScript;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * {@link OrderProgramCacheReverseService} 的单元测试。
 * <p>
 * 这族逻辑原属 OrderService：它只依赖 Redis 三区 Hash、节目服务与订单表只读查询，
 * 与订单状态机无关。拆出来后用例从 1500 行的 OrderServiceTest 里独立，
 * 「改退款」不再需要重跑「改座位回写」的 20 多个用例。
 * <p>
 * 覆盖重点：三区迁移的入参契约（哪些 key、哪些 field、TTL 参数）、
 * 对立区占用的跳过语义、V1/V2 两条 DB 收敛路径的分叉。
 */
class OrderProgramCacheReverseServiceTest {

    private OrderProgramCacheReverseService service;
    private OrderMapper orderMapper;
    private ProgramClient programClient;
    private RedisCache redisCache;
    private OrderProgramCacheRollbackOperate orderProgramCacheRollbackOperate;

    private static final Long ORDER_NUMBER = 1001L;
    private static final Long USER_ID = 1L;
    private static final Long PROGRAM_ID = 10L;
    private static final Long IDENTIFIER_ID = 99L;
    private static final Long TICKET_CATEGORY_ID = 200L;
    private static final Long SEAT_ID = 3000L;
    private static final Long TICKET_USER_ID = 4000L;

    @BeforeAll
    static void initSpringUtil() {
        // RedisKeyBuild 每次构建 key 都要读环境前缀，不初始化会 NPE
        ConfigurableApplicationContext context = mock(ConfigurableApplicationContext.class);
        when(context.getEnvironment()).thenReturn(mock(ConfigurableEnvironment.class));
        new SpringUtil().initialize(context);
    }

    @AfterAll
    static void clearSpringUtil() {
        new SpringUtil().initialize(null);
    }

    @BeforeEach
    void setUp() {
        orderMapper = mock(OrderMapper.class);
        programClient = mock(ProgramClient.class);
        redisCache = mock(RedisCache.class);
        orderProgramCacheRollbackOperate = mock(OrderProgramCacheRollbackOperate.class);
        service = new OrderProgramCacheReverseService(orderMapper, programClient, redisCache,
                orderProgramCacheRollbackOperate);
    }

    // ==================== 限购计数回退 safeRollbackAccountOrderCount ====================

    @Test
    void safeRollbackAccountOrderCount按用户节目键安全回减() {
        service.safeRollbackAccountOrderCount(USER_ID, PROGRAM_ID, 2);

        String expectedKey = RedisKeyBuild.createRedisKey(RedisKeyManage.ACCOUNT_ORDER_COUNT, USER_ID, PROGRAM_ID)
                .getRelKey();
        verify(redisCache).executeScript(any(RedisScript.class), eq(List.of(expectedKey)), eq("2"));
    }

    @Test
    void safeRollbackAccountOrderCountLua异常时只记日志不抛出() {
        // 调用点在 afterCommit 里：Redis 抖动不能让已提交的取消操作抛错给上游
        doThrow(new RuntimeException("redis down")).when(redisCache)
                .executeScript(any(RedisScript.class), anyList(), any());

        assertDoesNotThrow(() -> service.safeRollbackAccountOrderCount(USER_ID, PROGRAM_ID, 1));
    }

    // ==================== 座位缓存操作 syncProgramCache ====================

    @Test
    void syncProgramCache座位集合为空时抛LOCK_SEAT_LIST_EMPTY() {
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> service.syncProgramCache(PROGRAM_ID, ORDER_NUMBER, new java.util.HashMap<>(),
                        OrderStatus.CANCEL, IDENTIFIER_ID, USER_ID, List.of(), ProgramOrderVersion.V1_VERSION.getValue()));
        assertEquals(BaseCode.LOCK_SEAT_LIST_EMPTY.getCode(), e.getCode());
    }

    @Test
    void syncProgramCacheV1支付时只收敛Redis不走一次性延迟消息() {
        SeatVo seatVo = new SeatVo();
        seatVo.setId(SEAT_ID);
        stubSeatHashByRegion((relKey, field) -> seatVo);
        java.util.Map<Long, List<Long>> seatMap = java.util.Map.of(TICKET_CATEGORY_ID, List.of(SEAT_ID));
        service.syncProgramCache(PROGRAM_ID, ORDER_NUMBER, seatMap, OrderStatus.PAY,
                IDENTIFIER_ID, USER_ID, List.of(), ProgramOrderVersion.V1_VERSION.getValue());
        verify(orderProgramCacheRollbackOperate).programCacheReverseOperate(anyList(), any(Object[].class));
        // V1 的 DB 收敛同样交给 outbox，方法本身不再投递一次性延迟消息
        verify(programClient, never()).operateProgramData(any());
    }

    @Test
    void syncProgramCacheV1取消时走缓存逆向操作归还库存() {
        SeatVo seatVo = new SeatVo();
        seatVo.setId(SEAT_ID);
        stubSeatHashByRegion((relKey, field) -> seatVo);
        java.util.Map<Long, List<Long>> seatMap = java.util.Map.of(TICKET_CATEGORY_ID, List.of(SEAT_ID));
        service.syncProgramCache(PROGRAM_ID, ORDER_NUMBER, seatMap, OrderStatus.CANCEL,
                IDENTIFIER_ID, USER_ID, List.of(), ProgramOrderVersion.V1_VERSION.getValue());
        verify(orderProgramCacheRollbackOperate).programCacheReverseOperate(anyList(), any(Object[].class));
        verify(programClient, never()).operateProgramData(any());
    }

    @Test
    void syncProgramCacheV2支付时只收敛Redis不直接调节目服务() {
        SeatVo seatVo = new SeatVo();
        seatVo.setId(SEAT_ID);
        stubSeatHashByRegion((relKey, field) -> seatVo);
        java.util.Map<Long, List<Long>> seatMap = java.util.Map.of(TICKET_CATEGORY_ID, List.of(SEAT_ID));
        service.syncProgramCache(PROGRAM_ID, ORDER_NUMBER, seatMap, OrderStatus.PAY,
                IDENTIFIER_ID, USER_ID, List.of(), ProgramOrderVersion.V2_VERSION.getValue());
        verify(orderProgramCacheRollbackOperate).programCacheReverseOperate(anyList(), any(Object[].class));
        // DB 收敛已移交 outbox：本方法不再做"尽力而为"的 Feign 调用（丢了就没人补）
        verify(programClient, never()).operateProgramData(any());
    }

    @Test
    void syncProgramCacheV2取消时走Lua且不直接调节目服务() {
        SeatVo seatVo = new SeatVo();
        seatVo.setId(SEAT_ID);
        stubSeatHashByRegion((relKey, field) -> seatVo);
        java.util.Map<Long, List<Long>> seatMap = java.util.Map.of(TICKET_CATEGORY_ID, List.of(SEAT_ID));
        service.syncProgramCache(PROGRAM_ID, ORDER_NUMBER, seatMap, OrderStatus.CANCEL,
                IDENTIFIER_ID, USER_ID, List.of(), ProgramOrderVersion.V2_VERSION.getValue());
        verify(orderProgramCacheRollbackOperate).programCacheReverseOperate(anyList(), any(Object[].class));
        verify(programClient, never()).operateProgramData(any());
        // V2 取消不走一次性消息，DB 收敛由 outbox 重试保证
    }

    @Test
    void syncProgramCache退款从已售区回迁到未售区() {
        SeatVo soldSeat = new SeatVo();
        soldSeat.setId(SEAT_ID);
        soldSeat.setProgramId(PROGRAM_ID);
        soldSeat.setTicketCategoryId(TICKET_CATEGORY_ID);
        soldSeat.setSellStatus(SellStatus.SOLD.getCode());
        stubSeatHashByRegion((relKey, field) -> relKey.contains("seat_sold_resolution_hash") ? soldSeat : null);
        java.util.Map<Long, List<Long>> seatMap = java.util.Map.of(TICKET_CATEGORY_ID, List.of(SEAT_ID));

        service.syncProgramCache(PROGRAM_ID, ORDER_NUMBER, seatMap, OrderStatus.REFUND,
                IDENTIFIER_ID, USER_ID, List.of(), ProgramOrderVersion.V2_VERSION.getValue());

        ArgumentCaptor<List> keysCaptor = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<Object[]> dataCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(orderProgramCacheRollbackOperate).programCacheReverseOperate(keysCaptor.capture(), dataCaptor.capture());
        assertEquals(String.valueOf(OrderStatus.REFUND.getCode()), keysCaptor.getValue().get(0));
        JSONArray addSeatData = JSON.parseArray(String.valueOf(dataCaptor.getValue()[1]));
        JSONObject seatData = addSeatData.getJSONObject(0);
        assertTrue(seatData.getString("seatHashKeyAdd").contains("no_sold"));
        assertTrue(seatData.getString("lockHashKey").contains("seat_sold_resolution_hash"));
        JSONObject seatJson = JSON.parseObject(seatData.getJSONArray("seatDataList").getString(1));
        assertEquals(SellStatus.NO_SOLD.getCode(), seatJson.getInteger("sellStatus"));
    }

    // ==================== 丢弃订单座位回滚 rollbackProgramSeatByDiscard ====================

    /**
     * 按「key 归属哪一区 + field 是哪个座位」分派批量读取的返回值。
     * <p>
     * 不用多个 {@code when(...argThat(...))}：Mockito 在录制阶段传进 matcher 的是占位符而非真实参数，
     * 多组 argThat 叠加时后面的录制会触发前面 lambda 对 null 解引用。
     */
    private void stubSeatHashByRegion(java.util.function.BiFunction<String, String, SeatVo> resolver) {
        doAnswer(invocation -> {
            RedisKeyBuild key = invocation.getArgument(0);
            List<String> fields = invocation.getArgument(1);
            Map<String, SeatVo> result = new HashMap<>(fields.size());
            for (String field : fields) {
                result.put(field, resolver.apply(key.getRelKey(), field));
            }
            return result;
        }).when(redisCache).multiGetForHashWithNulls(any(), anyList(), eq(SeatVo.class));
    }

    private OrderCreateMq buildRollbackMq() {
        OrderCreateMq orderCreateMq = new OrderCreateMq();
        orderCreateMq.setIdentifierId(IDENTIFIER_ID);
        orderCreateMq.setOrderNumber(ORDER_NUMBER);
        orderCreateMq.setProgramId(PROGRAM_ID);
        orderCreateMq.setUserId(USER_ID);
        orderCreateMq.setOrderVersion(ProgramOrderVersion.V2_VERSION.getValue());
        OrderTicketUserCreateDto ticketUserCreateDto = new OrderTicketUserCreateDto();
        ticketUserCreateDto.setSeatId(SEAT_ID);
        ticketUserCreateDto.setTicketCategoryId(TICKET_CATEGORY_ID);
        ticketUserCreateDto.setTicketUserId(TICKET_USER_ID);
        orderCreateMq.setOrderTicketUserCreateDtoList(List.of(ticketUserCreateDto));
        return orderCreateMq;
    }

    private void stubDbSeatsNoSold() {
        SeatSellStatusVo seatSellStatusVo = new SeatSellStatusVo();
        seatSellStatusVo.setSeatId(SEAT_ID);
        seatSellStatusVo.setSellStatus(SellStatus.NO_SOLD.getCode());
        when(programClient.selectSeatSellStatus(any())).thenReturn(ApiResponse.ok(List.of(seatSellStatusVo)));
    }

    @Test
    void rollbackProgramSeatByDiscard订单已存在时不回滚座位() {
        when(orderMapper.selectCount(any(Wrapper.class))).thenReturn(1L);
        service.rollbackProgramSeatByDiscard(buildRollbackMq());
        verify(orderProgramCacheRollbackOperate, never()).programCacheReverseOperate(anyList(), any(Object[].class));
    }

    @Test
    void rollbackProgramSeatByDiscard座位在锁定时释放并恢复余票() {
        when(orderMapper.selectCount(any(Wrapper.class))).thenReturn(0L);
        stubDbSeatsNoSold();
        SeatVo seatVo = new SeatVo();
        seatVo.setId(SEAT_ID);
        seatVo.setTicketCategoryId(TICKET_CATEGORY_ID);
        seatVo.setSellStatus(SellStatus.LOCK.getCode());
        stubSeatHashByRegion((relKey, field) -> seatVo);

        service.rollbackProgramSeatByDiscard(buildRollbackMq());

        ArgumentCaptor<List> keysCaptor = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<Object[]> dataCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(orderProgramCacheRollbackOperate).programCacheReverseOperate(keysCaptor.capture(), dataCaptor.capture());
        List<String> keys = keysCaptor.getValue();
        assertEquals(String.valueOf(OrderStatus.CANCEL.getCode()), keys.get(0));
        assertEquals(String.valueOf(PROGRAM_ID), keys.get(1));
        assertEquals(RecordType.INCREASE.getValue(), keys.get(4));

        Object[] data = dataCaptor.getValue();
        JSONArray unLockSeatJsonArray = JSON.parseArray(String.valueOf(data[0]));
        assertEquals(SEAT_ID, unLockSeatJsonArray.getJSONObject(0).getJSONArray("unLockSeatIdList").getLong(0));

        JSONArray addSeatDataJsonArray = JSON.parseArray(String.valueOf(data[1]));
        JSONObject seatDataList = addSeatDataJsonArray.getJSONObject(0);
        assertTrue(seatDataList.getString("seatHashKeyAdd").contains("no_sold"));
        JSONObject addSeatJson = JSON.parseObject(seatDataList.getJSONArray("seatDataList").getString(1));
        assertEquals(SellStatus.NO_SOLD.getCode(), addSeatJson.getInteger("sellStatus"));

        JSONArray ticketCategoryJsonArray = JSON.parseArray(String.valueOf(data[2]));
        assertEquals(TICKET_CATEGORY_ID, ticketCategoryJsonArray.getJSONObject(0).getLong("ticketCategoryId"));
        assertEquals(1, ticketCategoryJsonArray.getJSONObject(0).getInteger("count"));

        JSONArray seatUserJsonArray = JSON.parseArray(String.valueOf(data[3]));
        assertEquals(SEAT_ID, seatUserJsonArray.getJSONObject(0).getLong("seatId"));
        assertEquals(TICKET_USER_ID, seatUserJsonArray.getJSONObject(0).getLong("ticketUserId"));

        // 派生 hash 有效期随参数传给 Lua：座位/余票 30 分钟、流水在此基础上再保留 7 天。
        // 这两个参数缺失会让重建出来的 key 永久驻留，所以按契约断言。
        assertEquals("1800", String.valueOf(data[4]));
        assertEquals("604800", String.valueOf(data[5]));
    }

    @Test
    void rollbackProgramSeatByDiscard座位已被售出时跳过回滚() {
        when(orderMapper.selectCount(any(Wrapper.class))).thenReturn(0L);
        stubDbSeatsNoSold();
        SeatVo soldSeat = new SeatVo();
        soldSeat.setId(SEAT_ID);
        soldSeat.setTicketCategoryId(TICKET_CATEGORY_ID);
        soldSeat.setSellStatus(SellStatus.SOLD.getCode());
        // LOCK 区与目标区（no_sold）都查不到，但已售卖区有它 —— 说明这张座位已经被支付链占用，
        // 丢弃回滚不能把它改回未售，否则等于卖出去的座位又被放回池子里。
        stubSeatHashByRegion((relKey, field) -> relKey.contains("seat_sold_resolution_hash") ? soldSeat : null);
        service.rollbackProgramSeatByDiscard(buildRollbackMq());
        verify(orderProgramCacheRollbackOperate, never()).programCacheReverseOperate(anyList(), any(Object[].class));
    }

    // ==================== 8.11 取消/支付回写座位缓存不全 ====================

    @Test
    void syncProgramCache锁定区整片缺失时仍按订单座位回写并回补余票() {
        // 压测里关单后上千个锁座不收敛的根因：创建订单成功时座位已被挪出 LOCK 区、
        // 缓存重建会整片覆盖 LOCK 区，于是取消时 LOCK 区查不到这批座位。
        // 整票档跳过是不行的 → 座位永远停在锁定、余票不回补。
        // 现在必须用订单自带的 seatId + ticketCategoryId 兜底，照常生成 Lua 入参。
        stubSeatHashByRegion((relKey, field) -> null);
        Map<Long, List<Long>> seatMap = Map.of(TICKET_CATEGORY_ID, List.of(SEAT_ID));

        service.syncProgramCache(PROGRAM_ID, ORDER_NUMBER, seatMap, OrderStatus.CANCEL,
                IDENTIFIER_ID, USER_ID, List.of(), ProgramOrderVersion.V2_VERSION.getValue());

        ArgumentCaptor<Object[]> dataCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(orderProgramCacheRollbackOperate).programCacheReverseOperate(anyList(), dataCaptor.capture());
        Object[] data = dataCaptor.getValue();

        JSONArray unLockSeatJsonArray = JSON.parseArray(String.valueOf(data[0]));
        assertEquals(1, unLockSeatJsonArray.size(), "锁座释放列表不能为空，否则座位永远停在 LOCK 区");
        assertEquals(SEAT_ID, unLockSeatJsonArray.getJSONObject(0)
                .getJSONArray("unLockSeatIdList").getLong(0));

        JSONArray addSeatDataJsonArray = JSON.parseArray(String.valueOf(data[1]));
        assertEquals(1, addSeatDataJsonArray.size());
        List<String> seatDataList = addSeatDataJsonArray.getJSONObject(0).getJSONArray("seatDataList")
                .toJavaList(String.class);
        assertEquals(2, seatDataList.size(), "每个座位两个元素：id + 座位 JSON");
        assertEquals(String.valueOf(SEAT_ID), seatDataList.get(0));
        JSONObject seatJson = JSON.parseObject(seatDataList.get(1));
        assertEquals(SEAT_ID, seatJson.getLong("id"));
        assertEquals(PROGRAM_ID, seatJson.getLong("programId"));
        assertEquals(TICKET_CATEGORY_ID, seatJson.getLong("ticketCategoryId"));
        assertEquals(SellStatus.NO_SOLD.getCode(), seatJson.getInteger("sellStatus"));

        JSONArray ticketCategoryJsonArray = JSON.parseArray(String.valueOf(data[2]));
        assertEquals(1, ticketCategoryJsonArray.getJSONObject(0).getInteger("count"),
                "余票回补数必须等于实际迁移的座位数");
    }

    @Test
    void syncProgramCache部分座位只在目标区时保留其展示字段() {
        Long seatOnlyInSold = SEAT_ID + 1;
        SeatVo lockSeat = new SeatVo();
        lockSeat.setId(SEAT_ID);
        lockSeat.setProgramId(PROGRAM_ID);
        lockSeat.setTicketCategoryId(TICKET_CATEGORY_ID);
        lockSeat.setRowCode(3);
        lockSeat.setColCode(5);
        lockSeat.setPrice(new BigDecimal("100.00"));
        SeatVo soldSeat = new SeatVo();
        soldSeat.setId(seatOnlyInSold);
        soldSeat.setProgramId(PROGRAM_ID);
        soldSeat.setTicketCategoryId(TICKET_CATEGORY_ID);
        soldSeat.setRowCode(7);
        soldSeat.setColCode(9);
        soldSeat.setPrice(new BigDecimal("200.00"));
        // 关单要变成未售，所以「目标区」是 no_sold、「对立区」是 sold。
        // 第一个座位还在 LOCK 区；第二个已被支付链挪到 sold 区（不该覆盖，但这里构造的是目标区取值场景）。
        stubSeatHashByRegion((relKey, field) -> {
            if (relKey.contains("seat_lock_resolution_hash") && String.valueOf(SEAT_ID).equals(field)) {
                return lockSeat;
            }
            if (relKey.contains("seat_no_sold_resolution_hash") && String.valueOf(seatOnlyInSold).equals(field)) {
                return soldSeat;
            }
            return null;
        });
        Map<Long, List<Long>> seatMap = Map.of(TICKET_CATEGORY_ID, List.of(SEAT_ID, seatOnlyInSold));

        service.syncProgramCache(PROGRAM_ID, ORDER_NUMBER, seatMap, OrderStatus.CANCEL,
                IDENTIFIER_ID, USER_ID, List.of(), ProgramOrderVersion.V2_VERSION.getValue());

        ArgumentCaptor<Object[]> dataCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(orderProgramCacheRollbackOperate).programCacheReverseOperate(anyList(), dataCaptor.capture());
        JSONArray addSeatDataJsonArray = JSON.parseArray(String.valueOf(dataCaptor.getValue()[1]));
        List<String> seatDataList = addSeatDataJsonArray.getJSONObject(0).getJSONArray("seatDataList")
                .toJavaList(String.class);
        assertEquals(4, seatDataList.size(), "两个座位四条元素");
        JSONObject second = JSON.parseObject(seatDataList.get(3));
        assertEquals(seatOnlyInSold, second.getLong("id"));
        assertEquals(7, second.getInteger("rowCode"), "从目标区取到的座位要保留排号，否则座位详情会缺字段");
        assertEquals(9, second.getInteger("colCode"));
        assertEquals(0, new BigDecimal("200.00").compareTo(second.getBigDecimal("price")));
    }

    @Test
    void syncProgramCache座位已被售出时跳过不覆盖() {
        SeatVo soldSeat = new SeatVo();
        soldSeat.setId(SEAT_ID);
        soldSeat.setTicketCategoryId(TICKET_CATEGORY_ID);
        soldSeat.setSellStatus(SellStatus.SOLD.getCode());
        stubSeatHashByRegion((relKey, field) -> relKey.contains("seat_sold_resolution_hash") ? soldSeat : null);
        Map<Long, List<Long>> seatMap = Map.of(TICKET_CATEGORY_ID, List.of(SEAT_ID));

        service.syncProgramCache(PROGRAM_ID, ORDER_NUMBER, seatMap, OrderStatus.CANCEL,
                IDENTIFIER_ID, USER_ID, List.of(), ProgramOrderVersion.V2_VERSION.getValue());

        // 一个能被迁移的座位都没有：既不放座、也不回补余票，直接跳过整条 Redis 回写。
        verify(orderProgramCacheRollbackOperate, never()).programCacheReverseOperate(anyList(), any(Object[].class));
    }
}
