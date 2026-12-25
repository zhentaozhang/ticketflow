package com.ticketflow.program.service.inventory;

import com.ticketflow.program.service.order.ProgramOrderCompensationService;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.ticketflow.contract.client.OrderClient;
import com.ticketflow.api.ApiResponse;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.contract.vo.SeatVo;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 孤儿锁座回收的裁决测试。
 * <p>
 * 这里用 mock 而不是 Testcontainers：回收动作本身（座位状态迁移 + owner 校验）已经由
 * {@code ProgramLuaScriptIT} 在真实 Redis 上覆盖了，本类要证明的是<b>裁决逻辑</b>——
 * 什么时候该动、什么时候绝对不能动。这两件事混在一个 IT 里会让失败原因难以分辨。
 */
@ExtendWith(MockitoExtension.class)
class ProgramRecordOrphanScannerTest {

    private static final long PROGRAM_ID = 9001L;
    private static final long USER_ID = 5001L;
    private static final long ORDER_NUMBER = 800000000000000111L;
    private static final String IDENTIFIER_ID = "reduce_7001_5001";

    @Mock
    private RedisCache redisCache;

    @Mock
    private ProgramOrderCompensationService compensationService;

    @Mock
    private OrderClient orderClient;

    @Spy
    private SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

    @InjectMocks
    private ProgramRecordOrphanScanner scanner;

    @BeforeEach
    void setUp() {
        // 白名单收敛到单节目，避免走 SCAN；同步执行一轮，断言不依赖异步调度
        scanner.configure(true, false, 10L, String.valueOf(PROGRAM_ID));
    }

    @Test
    @DisplayName("IT-1 下单后没有订单行 → 回滚座位并删除流水")
    void reclaimWhenOrderMissing() {
        givenRecords(record(System.currentTimeMillis() - 3600_000L));
        givenOrderExists(false);

        scanner.scanOnce();

        verify(compensationService).rollbackProgramCache(eq(PROGRAM_ID), eq(ORDER_NUMBER),
                anyList(), eq(OrderStatus.CANCEL));
        verify(redisCache).delForHash(any(RedisKeyBuild.class), eq(IDENTIFIER_ID));
        assertEquals(1L, meterRegistry.counter("ticketflow_orphan_reclaim_total",
                "result", "success").count());
    }

    @Test
    @DisplayName("IT-2 订单已存在 → 不回收（正常在途，交给对账）")
    void skipWhenOrderExists() {
        givenRecords(record(System.currentTimeMillis() - 3600_000L));
        givenOrderExists(true);

        scanner.scanOnce();

        verify(compensationService, never()).rollbackProgramCache(any(), any(), anyList(), any());
        verify(redisCache, never()).delForHash(any(RedisKeyBuild.class), anyString());
    }

    @Test
    @DisplayName("IT-3 流水未超阈值 → 不处理（订单可能正在建）")
    void skipWhenWithinThreshold() {
        // 刚写完 1 分钟，阈值 10 分钟
        givenRecords(record(System.currentTimeMillis() - 60_000L));

        scanner.scanOnce();

        verify(compensationService, never()).rollbackProgramCache(any(), any(), anyList(), any());
        // 连订单查询都不该发生：省掉一次无谓的 Feign
        verify(orderClient, never()).exists(any());
    }

    @Test
    @DisplayName("IT-4 回滚失败（座位已不属于该订单）→ 保留流水，下一轮重试")
    void keepRecordWhenRollbackFails() {
        givenRecords(record(System.currentTimeMillis() - 3600_000L));
        givenOrderExists(false);
        doThrow(new IllegalStateException("owner mismatch"))
                .when(compensationService).rollbackProgramCache(any(), any(), anyList(), any());

        scanner.scanOnce();

        // 流水必须保留：删了就没法重试，这条锁座会永久变成死锁
        verify(redisCache, never()).delForHash(any(RedisKeyBuild.class), anyString());
        assertEquals(1L, meterRegistry.counter("ticketflow_orphan_reclaim_total",
                "result", "error").count());
    }

    @Test
    @DisplayName("dry-run 只统计不回收")
    void dryRunOnlyCounts() throws Exception {
        scanner.configure(true, true, 10L, String.valueOf(PROGRAM_ID));
        givenRecords(record(System.currentTimeMillis() - 3600_000L));
        givenOrderExists(false);

        scanner.scanOnce();

        verify(compensationService, never()).rollbackProgramCache(any(), any(), anyList(), any());
        verify(redisCache, never()).delForHash(any(RedisKeyBuild.class), anyString());
        assertEquals(1L, meterRegistry.counter("ticketflow_orphan_reclaim_total",
                "result", "dry_run").count());
    }

    @Test
    @DisplayName("老流水（没有 orderNumber/userId）一律不动")
    void skipLegacyRecordWithoutOrderNumber() {
        JSONObject legacy = new JSONObject();
        legacy.put("recordType", "reduce");
        legacy.put("timestamp", System.currentTimeMillis() - 3600_000L);
        JSONArray categories = new JSONArray();
        JSONObject category = new JSONObject();
        category.put("ticketCategoryId", 6L);
        JSONArray seats = new JSONArray();
        JSONObject seat = new JSONObject();
        seat.put("seatId", 1L);
        seats.add(seat);
        category.put("seatRecordList", seats);
        categories.add(category);
        legacy.put("ticketCategoryRecordList", categories);

        Map<String, String> records = new LinkedHashMap<>();
        records.put(IDENTIFIER_ID, legacy.toJSONString());
        givenRecordEntries(records);

        scanner.scanOnce();

        verify(compensationService, never()).rollbackProgramCache(any(), any(), anyList(), any());
    }

    @Test
    @DisplayName("订单查询失败 → 按存在处理，绝不回收")
    void failClosedWhenOrderQueryFails() {
        givenRecords(record(System.currentTimeMillis() - 3600_000L));
        when(orderClient.exists(any())).thenThrow(new IllegalStateException("feign down"));

        scanner.scanOnce();

        // 查不到就回收 = 把正常订单的座位放回可售池 = 超卖。宁可留一条锁座。
        verify(compensationService, never()).rollbackProgramCache(any(), any(), anyList(), any());
    }

    @Test
    @DisplayName("订单查询返回失败码 → 同样按存在处理")
    void failClosedWhenOrderQueryReturnsErrorCode() {
        givenRecords(record(System.currentTimeMillis() - 3600_000L));
        when(orderClient.exists(any())).thenReturn(ApiResponse.error(BaseCode.SYSTEM_ERROR));

        scanner.scanOnce();

        verify(compensationService, never()).rollbackProgramCache(any(), any(), anyList(), any());
    }

    @Test
    @DisplayName("回滚时把流水里的座位与票档原样交给补偿服务")
    void passSeatsAndCategoriesToRollback() {
        givenRecords(record(System.currentTimeMillis() - 3600_000L));
        givenOrderExists(false);

        scanner.scanOnce();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<SeatVo>> captor = ArgumentCaptor.forClass(List.class);
        verify(compensationService).rollbackProgramCache(any(), any(), captor.capture(), any());
        List<SeatVo> seats = captor.getValue();
        assertEquals(2, seats.size());
        assertTrue(seats.stream().allMatch(seat -> seat.getTicketCategoryId() == 6L));
        assertTrue(seats.stream().allMatch(seat -> seat.getProgramId() == PROGRAM_ID));
        // 回收成功后必须把限购额度一并退回：座位回滚了但额度被吞，用户会被 50009 拒到 TTL 到期
        verify(compensationService).rollbackAccountLimit(eq(USER_ID), eq(PROGRAM_ID), eq(2));
    }

    // ==================== 辅助 ====================

    private void givenRecords(String json) {
        Map<String, String> records = new LinkedHashMap<>();
        records.put(IDENTIFIER_ID, json);
        givenRecordEntries(records);
    }

    @SuppressWarnings("unchecked")
    private void givenRecordEntries(Map<String, String> records) {
        doAnswer(invocation -> {
            BiPredicate<String, String> consumer = invocation.getArgument(2);
            for (Map.Entry<String, String> entry : records.entrySet()) {
                if (!consumer.test(entry.getKey(), entry.getValue())) {
                    break;
                }
            }
            return null;
        }).when(redisCache).scanHash(any(RedisKeyBuild.class), anyLong(), any());
    }

    private void givenOrderExists(boolean exists) {
        when(orderClient.exists(any())).thenReturn(ApiResponse.ok(exists));
    }

    /**
     * 构造一条与 Lua 写出格式一致的下单流水。
     */
    private String record(long timestamp) {
        JSONObject root = new JSONObject();
        root.put("recordType", "reduce");
        root.put("timestamp", timestamp);
        root.put("orderNumber", ORDER_NUMBER);
        root.put("userId", USER_ID);
        JSONArray categories = new JSONArray();
        JSONObject category = new JSONObject();
        category.put("ticketCategoryId", 6L);
        category.put("beforeAmount", 20L);
        category.put("afterAmount", 18L);
        category.put("changeAmount", 2L);
        JSONArray seats = new JSONArray();
        for (long seatId : new long[]{1L, 2L}) {
            JSONObject seat = new JSONObject();
            seat.put("ticketCategoryId", 6L);
            seat.put("seatId", seatId);
            seat.put("beforeStatus", 1);
            seat.put("afterStatus", 2);
            seats.add(seat);
        }
        category.put("seatRecordList", seats);
        categories.add(category);
        root.put("ticketCategoryRecordList", categories);
        return JSON.toJSONString(root);
    }

    private static <T> List<T> anyList() {
        return org.mockito.ArgumentMatchers.anyList();
    }
}
