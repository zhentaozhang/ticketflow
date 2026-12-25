package com.ticketflow.order.service;

import com.ticketflow.order.service.order.OrderProgramCacheReverseService;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.ticketflow.order.cache.operate.OrderProgramCacheRollbackOperate;
import com.ticketflow.contract.client.ProgramClient;
import com.ticketflow.api.ApiResponse;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.core.SpringUtil;
import com.ticketflow.contract.domain.OrderCreateMq;
import com.ticketflow.contract.dto.DarkPoolReleaseDto;
import com.ticketflow.contract.dto.OrderTicketUserCreateDto;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.ProgramOrderVersion;
import com.ticketflow.enums.RecordType;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.contract.vo.SeatSellStatusVo;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link OrderProgramCacheReverseService} 单元测试：位图权威的支付/取消/退款迁移入参契约。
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
    private static final Long DENSE_IDX = 7L;
    private static final Long TICKET_USER_ID = 4000L;

    @BeforeAll
    static void initSpringUtil() {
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

    private void stubDenseIndex() {
        when(redisCache.multiGetForHashWithNulls(any(RedisKeyBuild.class), anyList(), eq(String.class)))
                .thenAnswer(invocation -> {
                    RedisKeyBuild key = invocation.getArgument(0);
                    List<String> fields = invocation.getArgument(1);
                    Map<String, String> result = new HashMap<>();
                    if (key.getRelKey().contains("dense_index")) {
                        for (String field : fields) {
                            result.put(field, String.valueOf(DENSE_IDX));
                        }
                    }
                    return result;
                });
    }

    @Test
    void safeRollbackAccountOrderCount按用户节目键安全回减() {
        service.safeRollbackAccountOrderCount(USER_ID, PROGRAM_ID, 2);
        String expectedKey = RedisKeyBuild.createRedisKey(RedisKeyManage.ACCOUNT_ORDER_COUNT, USER_ID, PROGRAM_ID)
                .getRelKey();
        verify(redisCache).executeScript(any(RedisScript.class), eq(List.of(expectedKey)), eq("2"));
    }

    @Test
    void safeRollbackAccountOrderCountLua异常时只记日志不抛出() {
        doThrow(new RuntimeException("redis down")).when(redisCache)
                .executeScript(any(RedisScript.class), anyList(), any());
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(
                () -> service.safeRollbackAccountOrderCount(USER_ID, PROGRAM_ID, 1));
    }

    @Test
    void syncProgramCache座位集合为空时抛LOCK_SEAT_LIST_EMPTY() {
        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> service.syncProgramCache(PROGRAM_ID, ORDER_NUMBER, new HashMap<>(),
                        OrderStatus.CANCEL, IDENTIFIER_ID, USER_ID, List.of()));
        assertEquals(BaseCode.LOCK_SEAT_LIST_EMPTY.getCode(), e.getCode());
    }

    @Test
    void syncProgramCache支付时按位图入参落已售且不走Feign回推() {
        stubDenseIndex();
        Map<Long, List<Long>> seatMap = Map.of(TICKET_CATEGORY_ID, List.of(SEAT_ID));

        service.syncProgramCache(PROGRAM_ID, ORDER_NUMBER, seatMap, OrderStatus.PAY,
                IDENTIFIER_ID, USER_ID, List.of());

        ArgumentCaptor<List> keysCaptor = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<Object[]> dataCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(orderProgramCacheRollbackOperate).programCacheReverseOperate(keysCaptor.capture(), dataCaptor.capture());
        assertEquals(String.valueOf(OrderStatus.PAY.getCode()), keysCaptor.getValue().get(0));
        assertEquals(RecordType.CHANGE_STATUS.getValue(), keysCaptor.getValue().get(4));
        JSONArray seatDataArray = JSON.parseArray(String.valueOf(dataCaptor.getValue()[1]));
        JSONObject seatData = seatDataArray.getJSONObject(0);
        JSONObject seatJson = JSON.parseObject(seatData.getJSONArray("seatDataList").getString(1));
        assertEquals(SellStatus.SOLD.getCode(), seatJson.getInteger("sellStatus"));
        assertEquals(DENSE_IDX.intValue(), seatJson.getIntValue("denseIdx"));
        assertEquals(String.valueOf(TICKET_CATEGORY_ID), seatJson.getString("ticketCategoryId"));
        verify(programClient, never()).operateProgramData(any());
    }

    @Test
    void syncProgramCache取消时回迁未售并释放暗池() {
        stubDenseIndex();
        when(programClient.releaseToDarkPool(any())).thenReturn(ApiResponse.ok(List.of()));
        Map<Long, List<Long>> seatMap = Map.of(TICKET_CATEGORY_ID, List.of(SEAT_ID));

        service.syncProgramCache(PROGRAM_ID, ORDER_NUMBER, seatMap, OrderStatus.CANCEL,
                IDENTIFIER_ID, USER_ID, List.of());

        ArgumentCaptor<Object[]> dataCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(orderProgramCacheRollbackOperate).programCacheReverseOperate(anyList(), dataCaptor.capture());
        JSONObject seatJson = JSON.parseObject(JSON.parseArray(String.valueOf(dataCaptor.getValue()[1]))
                .getJSONObject(0).getJSONArray("seatDataList").getString(1));
        assertEquals(SellStatus.NO_SOLD.getCode(), seatJson.getInteger("sellStatus"));
        ArgumentCaptor<DarkPoolReleaseDto> darkCaptor = ArgumentCaptor.forClass(DarkPoolReleaseDto.class);
        verify(programClient).releaseToDarkPool(darkCaptor.capture());
        assertEquals(SEAT_ID, darkCaptor.getValue().getSeatIds().get(0));
        verify(programClient, never()).operateProgramData(any());
    }

    @Test
    void syncProgramCache退款时按位图回迁未售() {
        stubDenseIndex();
        Map<Long, List<Long>> seatMap = Map.of(TICKET_CATEGORY_ID, List.of(SEAT_ID));

        service.syncProgramCache(PROGRAM_ID, ORDER_NUMBER, seatMap, OrderStatus.REFUND,
                IDENTIFIER_ID, USER_ID, List.of());

        ArgumentCaptor<List> keysCaptor = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<Object[]> dataCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(orderProgramCacheRollbackOperate).programCacheReverseOperate(keysCaptor.capture(), dataCaptor.capture());
        assertEquals(String.valueOf(OrderStatus.REFUND.getCode()), keysCaptor.getValue().get(0));
        JSONObject seatJson = JSON.parseObject(JSON.parseArray(String.valueOf(dataCaptor.getValue()[1]))
                .getJSONObject(0).getJSONArray("seatDataList").getString(1));
        assertEquals(SellStatus.NO_SOLD.getCode(), seatJson.getInteger("sellStatus"));
    }

    private OrderCreateMq buildRollbackMq() {
        OrderCreateMq orderCreateMq = new OrderCreateMq();
        orderCreateMq.setIdentifierId(IDENTIFIER_ID);
        orderCreateMq.setOrderNumber(ORDER_NUMBER);
        orderCreateMq.setProgramId(PROGRAM_ID);
        orderCreateMq.setUserId(USER_ID);
        orderCreateMq.setOrderVersion(ProgramOrderVersion.V2_VERSION.getValue());
        OrderTicketUserCreateDto dto = new OrderTicketUserCreateDto();
        dto.setSeatId(SEAT_ID);
        dto.setTicketCategoryId(TICKET_CATEGORY_ID);
        dto.setTicketUserId(TICKET_USER_ID);
        orderCreateMq.setOrderTicketUserCreateDtoList(List.of(dto));
        return orderCreateMq;
    }

    private void stubDbSeatsNoSold() {
        SeatSellStatusVo vo = new SeatSellStatusVo();
        vo.setSeatId(SEAT_ID);
        vo.setSellStatus(SellStatus.NO_SOLD.getCode());
        when(programClient.selectSeatSellStatus(any())).thenReturn(ApiResponse.ok(List.of(vo)));
    }

    @Test
    void rollbackProgramSeatByDiscard订单已存在时不回滚座位() {
        when(orderMapper.selectCount(any(Wrapper.class))).thenReturn(1L);
        service.rollbackProgramSeatByDiscard(buildRollbackMq());
        verify(orderProgramCacheRollbackOperate, never()).programCacheReverseOperate(anyList(), any(Object[].class));
    }

    @Test
    void rollbackProgramSeatByDiscard座位在锁定时按位图释放并恢复余票() {
        when(orderMapper.selectCount(any(Wrapper.class))).thenReturn(0L);
        stubDbSeatsNoSold();
        stubDenseIndex();

        service.rollbackProgramSeatByDiscard(buildRollbackMq());

        ArgumentCaptor<List> keysCaptor = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<Object[]> dataCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(orderProgramCacheRollbackOperate).programCacheReverseOperate(keysCaptor.capture(), dataCaptor.capture());
        assertEquals(String.valueOf(OrderStatus.CANCEL.getCode()), keysCaptor.getValue().get(0));
        assertEquals(String.valueOf(PROGRAM_ID), keysCaptor.getValue().get(1));
        assertEquals(RecordType.INCREASE.getValue(), keysCaptor.getValue().get(4));
        Object[] data = dataCaptor.getValue();
        JSONArray seatDataArray = JSON.parseArray(String.valueOf(data[1]));
        JSONObject seatJson = JSON.parseObject(seatDataArray.getJSONObject(0)
                .getJSONArray("seatDataList").getString(1));
        assertEquals(SellStatus.NO_SOLD.getCode(), seatJson.getInteger("sellStatus"));
        assertEquals(1, JSON.parseArray(String.valueOf(data[2])).getJSONObject(0).getIntValue("count"));
        assertEquals(SEAT_ID, JSON.parseArray(String.valueOf(data[3])).getJSONObject(0).getLong("seatId"));
        assertEquals("1800", String.valueOf(data[4]));
        assertEquals("604800", String.valueOf(data[5]));
    }

    @Test
    void rollbackProgramSeatByDiscard无密集下标映射时不调用Lua() {
        when(orderMapper.selectCount(any(Wrapper.class))).thenReturn(0L);
        stubDbSeatsNoSold();
        when(redisCache.multiGetForHashWithNulls(any(RedisKeyBuild.class), anyList(), eq(String.class)))
                .thenReturn(new HashMap<>());

        service.rollbackProgramSeatByDiscard(buildRollbackMq());

        verify(orderProgramCacheRollbackOperate, never()).programCacheReverseOperate(anyList(), any(Object[].class));
    }
}
