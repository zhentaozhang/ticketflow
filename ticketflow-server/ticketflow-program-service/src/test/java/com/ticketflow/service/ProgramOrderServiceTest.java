package com.ticketflow.service;

import com.ticketflow.service.domain.CreateOrderTemporaryData;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.ticketflow.toolkit.UidGenerator;
import com.ticketflow.client.OrderClient;
import com.ticketflow.mq.callback.FailureCallback;
import com.ticketflow.mq.callback.SuccessCallback;
import com.ticketflow.common.ApiResponse;
import com.ticketflow.domain.PendingOrder;
import com.ticketflow.domain.PurchaseSeat;
import com.ticketflow.dto.DelayOrderCancelDto;
import com.ticketflow.dto.OrderCreateDto;
import com.ticketflow.dto.OrderTicketUserCreateDto;
import com.ticketflow.dto.ProgramOrderCreateDto;
import com.ticketflow.dto.SeatDto;
import com.ticketflow.entity.ProgramRecordTask;
import com.ticketflow.entity.ProgramShowTime;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.ProgramOrderVersion;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.mapper.ProgramRecordTaskMapper;
import com.ticketflow.messaging.DelayOrderCancelSend;
import com.ticketflow.messaging.CreateOrderSend;
import com.ticketflow.cache.ProgramCacheCreateOrderData;
import com.ticketflow.cache.ProgramCacheCreateOrderOperate;
import com.ticketflow.cache.ProgramCacheRollbackOperate;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.core.SpringUtil;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.vo.ProgramVo;
import com.ticketflow.vo.SeatVo;
import com.ticketflow.vo.TicketCategoryVo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.kafka.support.SendResult;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.*;


import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProgramOrderServiceTest {

    @Spy
    @InjectMocks
    private ProgramOrderService programOrderService;

    private String createV2Order(ProgramOrderCreateDto dto, Integer orderVersion) {
        CreateOrderTemporaryData temporaryData = programOrderService.prepareProgramCacheForCreate(dto);
        return programOrderService.createNewAsyncAfterLock(dto, temporaryData, orderVersion);
    }

    @BeforeEach
    void setUp() {
        mockSpringUtil();
        mockSeatCacheExistsCheck(redisCache);
        // 限购配置 fail-closed 后，节目缓存缺失会直接拒绝下单；
        // 通用用例默认给一个"不限购(0)"的节目，避免每个用例都重复 stub。
        ProgramVo programVo = createProgramVo();
        programVo.setPerAccountLimitPurchaseCount(0);
        lenient().when(programService.getLocalOnly(PROGRAM_ID)).thenReturn(programVo);
    }

    private static void mockSpringUtil() {
        ConfigurableApplicationContext mockContext = mock(ConfigurableApplicationContext.class);
        ConfigurableEnvironment mockEnv = mock(ConfigurableEnvironment.class);
        lenient().when(mockContext.getEnvironment()).thenReturn(mockEnv);
        lenient().when(mockEnv.getProperty(eq("prefix.distinction.name"), anyString())).thenReturn("test");
        ReflectionTestUtils.setField(SpringUtil.class, "configurableApplicationContext", mockContext);
    }

    /**
     * mock 座位三区缓存存在性检查的 Redis 调用。
     * 默认返回 0（缓存未预热），走 listSeat 预热分支。
     */
    private static void mockSeatCacheExistsCheck(com.ticketflow.redis.RedisCache redisCache) {
        lenient().when(redisCache.executeScript(any(RedisScript.class), anyList())).thenReturn(0L);
        // 缓存就绪探测改为一次 pipeline hasKeys：默认 4 个 key 全部不存在（等价旧 hasKey=false），走预热分支
        lenient().when(redisCache.hasKeys(anyCollection()))
                .thenReturn(java.util.List.of(false, false, false, false));
    }

    @Mock private OrderClient orderClient;
    @Mock private UidGenerator uidGenerator;
    @Mock private ProgramCacheRollbackOperate programCacheRollbackOperate;
    @Mock private ProgramCacheCreateOrderOperate programCacheCreateOrderOperate;
    @Mock private DelayOrderCancelSend delayOrderCancelSend;
    @Mock private CreateOrderSend createOrderSend;
    @Mock private ProgramService programService;
    @Mock private ProgramShowTimeService programShowTimeService;
    @Mock private TicketCategoryService ticketCategoryService;
    @Mock private SeatService seatService;
    @Mock private ProgramRecordTaskMapper programRecordTaskMapper;
    @Mock private com.ticketflow.redis.RedisCache redisCache;
    @Mock private com.ticketflow.redisson.locallock.LocalLockCache localLockCache;

    private static final Long PROGRAM_ID = 501L;
    private static final Long USER_ID = 1001L;
    private static final Long TICKET_CATEGORY_ID = 5L;

    private ProgramShowTime createShowTime() {
        ProgramShowTime showTime = new ProgramShowTime();
        showTime.setProgramId(PROGRAM_ID);
        showTime.setShowTime(new Date(System.currentTimeMillis() + 86400000L));
        showTime.setShowDayTime(new Date());
        showTime.setShowWeekTime("周五");
        return showTime;
    }

    private TicketCategoryVo createTicketCategory(Long id) {
        TicketCategoryVo vo = new TicketCategoryVo();
        vo.setId(id);
        vo.setIntroduce("A区");
        vo.setPrice(new BigDecimal("100"));
        return vo;
    }

    private SeatVo createSeatVo(Long id, int row, int col, Long categoryId) {
        SeatVo seatVo = new SeatVo();
        seatVo.setId(id);
        seatVo.setProgramId(PROGRAM_ID);
        seatVo.setTicketCategoryId(categoryId);
        seatVo.setRowCode(row);
        seatVo.setColCode(col);
        seatVo.setPrice(new BigDecimal("100"));
        seatVo.setSellStatus(SellStatus.NO_SOLD.getCode());
        return seatVo;
    }

    private PurchaseSeat createPurchaseSeat(Long id, Long ticketUserId, Long categoryId) {
        PurchaseSeat ps = new PurchaseSeat();
        ps.setId(id);
        ps.setProgramId(PROGRAM_ID);
        ps.setTicketCategoryId(categoryId);
        ps.setTicketUserId(ticketUserId);
        ps.setRowCode(1);
        ps.setColCode(id.intValue());
        ps.setPrice(new BigDecimal("100"));
        ps.setSellStatus(SellStatus.NO_SOLD.getCode());
        return ps;
    }

    private ProgramVo createProgramVo() {
        ProgramVo vo = new ProgramVo();
        vo.setId(PROGRAM_ID);
        vo.setTitle("颜人中「MOMENT\u207f」演唱会-北京站");
        vo.setPlace("华熙LIVE");
        vo.setItemPicture("https://picsum.photos/seed/yanrenzhong/800/400");
        vo.setShowTime(new Date());
        vo.setPermitChooseSeat(1);
        return vo;
    }

    private ProgramOrderCreateDto createDtoWithSeats(int seatCount) {
        ProgramOrderCreateDto dto = new ProgramOrderCreateDto();
        dto.setProgramId(PROGRAM_ID);
        dto.setUserId(USER_ID);
        dto.setTicketUserIdList(new ArrayList<>());
        List<SeatDto> seatDtos = new ArrayList<>();
        for (int i = 0; i < seatCount; i++) {
            SeatDto seatDto = new SeatDto();
            seatDto.setId(50L + i);
            seatDto.setTicketCategoryId(TICKET_CATEGORY_ID);
            seatDto.setRowCode(1);
            seatDto.setColCode(i + 1);
            seatDto.setPrice(new BigDecimal("100"));
            seatDtos.add(seatDto);
            dto.getTicketUserIdList().add(2000L + i);
        }
        dto.setSeatDtoList(seatDtos);
        return dto;
    }

    // ==================== P0: getTicketCategoryList ====================

    @Nested
    class GetTicketCategoryList {

        @Test
        void withSeatSelection_Success() {
            ProgramOrderCreateDto dto = createDtoWithSeats(1);
            when(ticketCategoryService.listTicketCategoryByProgramId(eq(PROGRAM_ID), any()))
                    .thenReturn(List.of(createTicketCategory(TICKET_CATEGORY_ID)));

            List<TicketCategoryVo> result = programOrderService.getTicketCategoryList(dto, new Date());

            assertEquals(1, result.size());
            assertEquals(TICKET_CATEGORY_ID, result.get(0).getId());
        }

        @Test
        void withoutSeatSelection_Success() {
            ProgramOrderCreateDto dto = new ProgramOrderCreateDto();
            dto.setProgramId(PROGRAM_ID);
            dto.setTicketCategoryId(TICKET_CATEGORY_ID);
            when(ticketCategoryService.listTicketCategoryByProgramId(eq(PROGRAM_ID), any()))
                    .thenReturn(List.of(createTicketCategory(TICKET_CATEGORY_ID)));

            List<TicketCategoryVo> result = programOrderService.getTicketCategoryList(dto, new Date());

            assertEquals(1, result.size());
            assertEquals(TICKET_CATEGORY_ID, result.get(0).getId());
        }

        @Test
        void whenSeatTicketCategoryNotFound_ThrowsException() {
            ProgramOrderCreateDto dto = createDtoWithSeats(1);
            dto.getSeatDtoList().get(0).setTicketCategoryId(999L);
            when(ticketCategoryService.listTicketCategoryByProgramId(eq(PROGRAM_ID), any()))
                    .thenReturn(List.of(createTicketCategory(TICKET_CATEGORY_ID)));

            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> programOrderService.getTicketCategoryList(dto, new Date()));
            assertEquals(BaseCode.TICKET_CATEGORY_NOT_EXIST_V2.getCode(), ex.getCode());
        }

        @Test
        void whenCategoryNotFound_ThrowsException() {
            ProgramOrderCreateDto dto = new ProgramOrderCreateDto();
            dto.setProgramId(PROGRAM_ID);
            dto.setTicketCategoryId(999L);
            when(ticketCategoryService.listTicketCategoryByProgramId(eq(PROGRAM_ID), any()))
                    .thenReturn(List.of(createTicketCategory(TICKET_CATEGORY_ID)));

            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> programOrderService.getTicketCategoryList(dto, new Date()));
            assertEquals(BaseCode.TICKET_CATEGORY_NOT_EXIST_V2.getCode(), ex.getCode());
        }
    }

    // ==================== P0: prepareProgramCacheForCreate ====================

    @Nested
    class CreateOrderOperateProgramCacheResolution {

        @Test
        void withSeatSelection_Success() {
            ProgramOrderCreateDto dto = createDtoWithSeats(2);

            when(programShowTimeService.getShowTime(PROGRAM_ID))
                    .thenReturn(createShowTime());
            when(ticketCategoryService.listTicketCategoryByProgramId(eq(PROGRAM_ID), any()))
                    .thenReturn(List.of(createTicketCategory(TICKET_CATEGORY_ID)));
            when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
                    .thenReturn(List.of(createSeatVo(50L, 1, 1, TICKET_CATEGORY_ID)));
            Map<String, Long> remainMap = new HashMap<>();
            remainMap.put(String.valueOf(TICKET_CATEGORY_ID), 100L);
            when(ticketCategoryService.getRedisRemainNumber(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(remainMap);
            when(uidGenerator.getUid()).thenReturn(888L);

            List<PurchaseSeat> purchaseSeats = Arrays.asList(
                    createPurchaseSeat(50L, 2000L, TICKET_CATEGORY_ID),
                    createPurchaseSeat(51L, 2001L, TICKET_CATEGORY_ID));
            ProgramCacheCreateOrderData luaResult = new ProgramCacheCreateOrderData();
            luaResult.setCode(BaseCode.SUCCESS.getCode());
            luaResult.setPurchaseSeatList(purchaseSeats);
            when(programCacheCreateOrderOperate.programCacheOperate(anyList(), any()))
                    .thenReturn(luaResult);

            CreateOrderTemporaryData result =
                    programOrderService.prepareProgramCacheForCreate(dto);

            assertNotNull(result);
            assertEquals(888L, result.getIdentifierId().longValue());
            assertEquals(2, result.getPurchaseSeatList().size());
        }

        /**
         * 缓存整段缺失（40039）不是业务失败：重建一次缓存后重试一次，正常拿到座位。
         * 这一段对应 P1-38：以前 Lua 把「余票 hash 整段不在」当票档不存在(40010)、
         * 把「座位三区整段不在」当座位不存在(40001)，缓存冷启动期间下单 100% 失败。
         */
        @Test
        void withSeatSelection_WhenCacheSegmentMissing_RebuildsAndRetries() {
            ProgramOrderCreateDto dto = createDtoWithSeats(2);

            when(programShowTimeService.getShowTime(PROGRAM_ID))
                    .thenReturn(createShowTime());
            when(ticketCategoryService.listTicketCategoryByProgramId(eq(PROGRAM_ID), any()))
                    .thenReturn(List.of(createTicketCategory(TICKET_CATEGORY_ID)));
            when(uidGenerator.getUid()).thenReturn(888L);

            ProgramCacheCreateOrderData notReadyResult = new ProgramCacheCreateOrderData();
            notReadyResult.setCode(BaseCode.CACHE_NOT_READY.getCode());
            ProgramCacheCreateOrderData successResult = new ProgramCacheCreateOrderData();
            successResult.setCode(BaseCode.SUCCESS.getCode());
            successResult.setPurchaseSeatList(Arrays.asList(
                    createPurchaseSeat(50L, 2000L, TICKET_CATEGORY_ID),
                    createPurchaseSeat(51L, 2001L, TICKET_CATEGORY_ID)));
            when(programCacheCreateOrderOperate.programCacheOperate(anyList(), any()))
                    .thenReturn(notReadyResult)
                    .thenReturn(successResult);

            CreateOrderTemporaryData result =
                    programOrderService.prepareProgramCacheForCreate(dto);

            assertEquals(2, result.getPurchaseSeatList().size());
            verify(programCacheCreateOrderOperate, times(2)).programCacheOperate(anyList(), any());
            // 重建走 ensureTicketCategoryCache：入口兜底一次 + 重建一次，每个票档都要重新探测/加载
            verify(seatService, atLeast(2)).listSeat(anyLong(), anyLong(), anyLong(), any());
            verify(ticketCategoryService, atLeast(2)).getRedisRemainNumber(PROGRAM_ID, TICKET_CATEGORY_ID);
        }

        /**
         * 重建后仍然 40039：只重试一次，按真实错误码把 CACHE_NOT_READY 抛给调用方，不做无限重试。
         */
        @Test
        void withSeatSelection_WhenCacheStillMissingAfterRebuild_ThrowsCacheNotReady() {
            ProgramOrderCreateDto dto = createDtoWithSeats(2);

            when(programShowTimeService.getShowTime(PROGRAM_ID))
                    .thenReturn(createShowTime());
            when(ticketCategoryService.listTicketCategoryByProgramId(eq(PROGRAM_ID), any()))
                    .thenReturn(List.of(createTicketCategory(TICKET_CATEGORY_ID)));
            when(uidGenerator.getUid()).thenReturn(888L);

            ProgramCacheCreateOrderData notReadyResult = new ProgramCacheCreateOrderData();
            notReadyResult.setCode(BaseCode.CACHE_NOT_READY.getCode());
            when(programCacheCreateOrderOperate.programCacheOperate(anyList(), any()))
                    .thenReturn(notReadyResult);

            TicketFlowFrameException exception = assertThrows(TicketFlowFrameException.class,
                    () -> programOrderService.prepareProgramCacheForCreate(dto));
            assertEquals(BaseCode.CACHE_NOT_READY.getCode(), exception.getCode());
            verify(programCacheCreateOrderOperate, times(2)).programCacheOperate(anyList(), any());
        }

        @Test
        void withoutSeatSelection_Success() {
            ProgramOrderCreateDto dto = new ProgramOrderCreateDto();
            dto.setProgramId(PROGRAM_ID);
            dto.setUserId(USER_ID);
            dto.setTicketCategoryId(TICKET_CATEGORY_ID);
            dto.setTicketCount(2);
            dto.setTicketUserIdList(List.of(2000L, 2001L));

            when(programShowTimeService.getShowTime(PROGRAM_ID))
                    .thenReturn(createShowTime());
            when(ticketCategoryService.listTicketCategoryByProgramId(eq(PROGRAM_ID), any()))
                    .thenReturn(List.of(createTicketCategory(TICKET_CATEGORY_ID)));
            when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
                    .thenReturn(new ArrayList<>());
            Map<String, Long> remainMap = new HashMap<>();
            remainMap.put(String.valueOf(TICKET_CATEGORY_ID), 100L);
            when(ticketCategoryService.getRedisRemainNumber(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(remainMap);
            when(uidGenerator.getUid()).thenReturn(888L);

            // 应用层匹配：轻量排级索引中提供相邻座位
            when(seatService.getRowSeatIndex(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(adjacentRowSeatMap(50L, 51L, 52L));

            ProgramCacheCreateOrderData luaResult = new ProgramCacheCreateOrderData();
            luaResult.setCode(BaseCode.SUCCESS.getCode());
            luaResult.setPurchaseSeatList(List.of(
                    createPurchaseSeat(50L, 2000L, TICKET_CATEGORY_ID),
                    createPurchaseSeat(51L, 2001L, TICKET_CATEGORY_ID)));
            when(programCacheCreateOrderOperate.programCacheOperate(anyList(), any()))
                    .thenReturn(luaResult);

            CreateOrderTemporaryData result =
                    programOrderService.prepareProgramCacheForCreate(dto);

            assertNotNull(result);
            assertEquals(2, result.getPurchaseSeatList().size());
            ArgumentCaptor<List<String>> keysCaptor = ArgumentCaptor.forClass(List.class);
            ArgumentCaptor<String[]> dataCaptor = ArgumentCaptor.forClass(String[].class);
            verify(programCacheCreateOrderOperate).programCacheOperate(keysCaptor.capture(), dataCaptor.capture());
            // 不选座已改为应用层匹配，Lua 只负责校验+锁定：keys 首位标识为 "1"
            assertEquals("1", keysCaptor.getValue().get(0));
            // Lua 参数携带应用层匹配出的相邻座位（50,51），而非在 Redis 内全量匹配
            JSONArray seatDataArray = JSON.parseArray(String.valueOf(dataCaptor.getValue()[1]));
            JSONArray matchedSeatArray = JSON.parseArray(seatDataArray.getJSONObject(0).getString("seatDataList"));
            List<Long> matchedSeatIds = matchedSeatArray.stream().map(o -> ((JSONObject) o).getLong("id")).toList();
            assertEquals(List.of(50L, 51L), matchedSeatIds);
            // Lua 的 ARGV[6]/ARGV[7]：座位/余票有效期与流水保留时长，缺了它们新建的 key 就没有 TTL
            long cacheExpireSeconds = Long.parseLong(dataCaptor.getValue()[5]);
            long recordExpireSeconds = Long.parseLong(dataCaptor.getValue()[6]);
            assertTrue(cacheExpireSeconds >= 1800L, "座位/余票有效期不得短于 30 分钟：" + cacheExpireSeconds);
            assertEquals(cacheExpireSeconds + 604800L, recordExpireSeconds);
        }

        @Test
        void withoutSeatSelection_WhenNoAdjacentSeats_ThrowsSeatOccupy() {
            ProgramOrderCreateDto dto = new ProgramOrderCreateDto();
            dto.setProgramId(PROGRAM_ID);
            dto.setUserId(USER_ID);
            dto.setTicketCategoryId(TICKET_CATEGORY_ID);
            dto.setTicketCount(2);
            dto.setTicketUserIdList(List.of(2000L, 2001L));

            when(programShowTimeService.getShowTime(PROGRAM_ID))
                    .thenReturn(createShowTime());
            when(ticketCategoryService.listTicketCategoryByProgramId(eq(PROGRAM_ID), any()))
                    .thenReturn(List.of(createTicketCategory(TICKET_CATEGORY_ID)));
            when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
                    .thenReturn(new ArrayList<>());
            Map<String, Long> remainMap = new HashMap<>();
            remainMap.put(String.valueOf(TICKET_CATEGORY_ID), 100L);
            when(ticketCategoryService.getRedisRemainNumber(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(remainMap);
            when(uidGenerator.getUid()).thenReturn(888L);

            // 座位不连续（列号 1 和 3），匹配不到相邻的 2 个座位
            Map<String, List<SeatVo>> rowSeatMap = new HashMap<>();
            List<SeatVo> seats = new ArrayList<>();
            seats.add(createSeatVo(50L, 1, 1, TICKET_CATEGORY_ID));
            seats.add(createSeatVo(52L, 1, 3, TICKET_CATEGORY_ID));
            rowSeatMap.put("1", seats);
            when(seatService.getRowSeatIndex(PROGRAM_ID, TICKET_CATEGORY_ID)).thenReturn(rowSeatMap);

            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> programOrderService.prepareProgramCacheForCreate(dto));
            assertEquals(BaseCode.SEAT_OCCUPY.getCode(), ex.getCode());
            verify(programCacheCreateOrderOperate, never()).programCacheOperate(anyList(), any());
        }

        @Test
        void withoutSeatSelection_WhenSeatLockedByConcurrentOrder_RetriesAndSucceeds() {
            ProgramOrderCreateDto dto = new ProgramOrderCreateDto();
            dto.setProgramId(PROGRAM_ID);
            dto.setUserId(USER_ID);
            dto.setTicketCategoryId(TICKET_CATEGORY_ID);
            dto.setTicketCount(2);
            dto.setTicketUserIdList(List.of(2000L, 2001L));

            when(programShowTimeService.getShowTime(PROGRAM_ID))
                    .thenReturn(createShowTime());
            when(ticketCategoryService.listTicketCategoryByProgramId(eq(PROGRAM_ID), any()))
                    .thenReturn(List.of(createTicketCategory(TICKET_CATEGORY_ID)));
            when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
                    .thenReturn(new ArrayList<>());
            Map<String, Long> remainMap = new HashMap<>();
            remainMap.put(String.valueOf(TICKET_CATEGORY_ID), 100L);
            when(ticketCategoryService.getRedisRemainNumber(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(remainMap);
            when(uidGenerator.getUid()).thenReturn(888L);

            // 第一次 Lua 返回 40002（候选 50,51 被并发抢占），本地剔除后从剩余座位（52,53）重新匹配成功。
            when(seatService.getRowSeatIndex(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(adjacentRowSeatMap(50L, 51L, 52L, 53L));
            ProgramCacheCreateOrderData lockedResult = new ProgramCacheCreateOrderData();
            lockedResult.setCode(BaseCode.SEAT_LOCK.getCode());
            ProgramCacheCreateOrderData successResult = new ProgramCacheCreateOrderData();
            successResult.setCode(BaseCode.SUCCESS.getCode());
            successResult.setPurchaseSeatList(List.of(
                    createPurchaseSeat(52L, 2000L, TICKET_CATEGORY_ID),
                    createPurchaseSeat(53L, 2001L, TICKET_CATEGORY_ID)));
            when(programCacheCreateOrderOperate.programCacheOperate(anyList(), any()))
                    .thenReturn(lockedResult)
                    .thenReturn(successResult);

            CreateOrderTemporaryData result =
                    programOrderService.prepareProgramCacheForCreate(dto);

            assertNotNull(result);
            assertEquals(2, result.getPurchaseSeatList().size());
            assertEquals(List.of(52L, 53L),
                    result.getPurchaseSeatList().stream().map(PurchaseSeat::getId).toList());
            verify(programCacheCreateOrderOperate, times(2)).programCacheOperate(anyList(), any());
            verify(seatService, times(1)).getRowSeatIndex(PROGRAM_ID, TICKET_CATEGORY_ID);
        }

        @Test
        void withoutSeatSelection_WhenRetryExhausted_ThrowsLastError() {
            ProgramOrderCreateDto dto = new ProgramOrderCreateDto();
            dto.setProgramId(PROGRAM_ID);
            dto.setUserId(USER_ID);
            dto.setTicketCategoryId(TICKET_CATEGORY_ID);
            dto.setTicketCount(2);
            dto.setTicketUserIdList(List.of(2000L, 2001L));

            when(programShowTimeService.getShowTime(PROGRAM_ID))
                    .thenReturn(createShowTime());
            when(ticketCategoryService.listTicketCategoryByProgramId(eq(PROGRAM_ID), any()))
                    .thenReturn(List.of(createTicketCategory(TICKET_CATEGORY_ID)));
            when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
                    .thenReturn(new ArrayList<>());
            Map<String, Long> remainMap = new HashMap<>();
            remainMap.put(String.valueOf(TICKET_CATEGORY_ID), 100L);
            when(ticketCategoryService.getRedisRemainNumber(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(remainMap);
            when(uidGenerator.getUid()).thenReturn(888L);

            when(seatService.getRowSeatIndex(PROGRAM_ID, TICKET_CATEGORY_ID)).thenReturn(adjacentRowSeatMap(50L, 51L));
            ProgramCacheCreateOrderData lockedResult = new ProgramCacheCreateOrderData();
            lockedResult.setCode(BaseCode.SEAT_LOCK.getCode());
            when(programCacheCreateOrderOperate.programCacheOperate(anyList(), any()))
                    .thenReturn(lockedResult);

            // 唯一一组候选被抢占并本地剔除后，剩余座位不足以再凑出相邻票数 → SEAT_OCCUPY
            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> programOrderService.prepareProgramCacheForCreate(dto));
            assertEquals(BaseCode.SEAT_OCCUPY.getCode(), ex.getCode());
        }

        private Map<String, List<SeatVo>> adjacentRowSeatMap(Long... seatIds) {
            Map<String, List<SeatVo>> rowSeatMap = new HashMap<>();
            List<SeatVo> seats = new ArrayList<>();
            int col = 1;
            for (Long seatId : seatIds) {
                seats.add(createSeatVo(seatId, 1, col++, TICKET_CATEGORY_ID));
            }
            rowSeatMap.put("1", seats);
            return rowSeatMap;
        }

        @Test
        void whenLuaFails_ThrowsException() {
            ProgramOrderCreateDto dto = createDtoWithSeats(1);

            when(programShowTimeService.getShowTime(PROGRAM_ID))
                    .thenReturn(createShowTime());
            when(ticketCategoryService.listTicketCategoryByProgramId(eq(PROGRAM_ID), any()))
                    .thenReturn(List.of(createTicketCategory(TICKET_CATEGORY_ID)));
            when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
                    .thenReturn(new ArrayList<>());
            Map<String, Long> remainMap = new HashMap<>();
            remainMap.put(String.valueOf(TICKET_CATEGORY_ID), 100L);
            when(ticketCategoryService.getRedisRemainNumber(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(remainMap);
            when(uidGenerator.getUid()).thenReturn(888L);

            ProgramCacheCreateOrderData luaResult = new ProgramCacheCreateOrderData();
            luaResult.setCode(BaseCode.SEAT_LOCK.getCode());
            when(programCacheCreateOrderOperate.programCacheOperate(anyList(), any()))
                    .thenReturn(luaResult);

            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> programOrderService.prepareProgramCacheForCreate(dto));
            assertEquals(BaseCode.SEAT_LOCK.getCode(), ex.getCode());
        }
    }

    // ==================== P0: matchAdjacentSeatsInRowMap 应用层相邻座位匹配 ====================

    @Nested
    class MatchAdjacentSeats {

        private Map<String, List<SeatVo>> rowMap(SeatVo... seats) {
            Map<String, List<SeatVo>> map = new LinkedHashMap<>();
            for (SeatVo seat : seats) {
                map.computeIfAbsent(String.valueOf(seat.getRowCode()), key -> new ArrayList<>()).add(seat);
            }
            return map;
        }

        @Test
        void sameRowConsecutiveColumns_ReturnsMatchedSeats() {
            Map<String, List<SeatVo>> rows = rowMap(
                    createSeatVo(1L, 1, 1, TICKET_CATEGORY_ID),
                    createSeatVo(2L, 1, 2, TICKET_CATEGORY_ID),
                    createSeatVo(3L, 1, 3, TICKET_CATEGORY_ID));
            List<SeatVo> matched = programOrderService.matchAdjacentSeatsInRowMap(rows, 2);
            assertEquals(2, matched.size());
            assertEquals(1L, matched.get(0).getId().longValue());
            assertEquals(2L, matched.get(1).getId().longValue());
        }

        @Test
        void multipleRows_MatchesWithinFirstRowWithEnoughSeats() {
            Map<String, List<SeatVo>> rows = rowMap(
                    createSeatVo(1L, 1, 1, TICKET_CATEGORY_ID),
                    createSeatVo(2L, 1, 2, TICKET_CATEGORY_ID),
                    createSeatVo(3L, 2, 1, TICKET_CATEGORY_ID),
                    createSeatVo(4L, 2, 2, TICKET_CATEGORY_ID));
            List<SeatVo> matched = programOrderService.matchAdjacentSeatsInRowMap(rows, 2);
            assertEquals(2, matched.size());
            assertEquals(1L, matched.get(0).getId().longValue());
        }

        @Test
        void gapInColumns_SkipsToNextAdjacentWindow() {
            Map<String, List<SeatVo>> rows = rowMap(
                    createSeatVo(1L, 1, 1, TICKET_CATEGORY_ID),
                    createSeatVo(2L, 1, 2, TICKET_CATEGORY_ID),
                    createSeatVo(4L, 1, 5, TICKET_CATEGORY_ID),
                    createSeatVo(5L, 1, 6, TICKET_CATEGORY_ID));
            List<SeatVo> matched = programOrderService.matchAdjacentSeatsInRowMap(rows, 2);
            assertEquals(2, matched.size());
            assertEquals(1L, matched.get(0).getId().longValue());
            assertEquals(2L, matched.get(1).getId().longValue());
        }

        @Test
        void differentRows_NeverMatches() {
            Map<String, List<SeatVo>> rows = rowMap(
                    createSeatVo(1L, 1, 1, TICKET_CATEGORY_ID),
                    createSeatVo(2L, 2, 2, TICKET_CATEGORY_ID));
            assertTrue(programOrderService.matchAdjacentSeatsInRowMap(rows, 2).isEmpty());
        }

        @Test
        void insufficientSeats_ReturnsEmpty() {
            Map<String, List<SeatVo>> rows = rowMap(
                    createSeatVo(1L, 1, 1, TICKET_CATEGORY_ID),
                    createSeatVo(2L, 1, 2, TICKET_CATEGORY_ID));
            assertTrue(programOrderService.matchAdjacentSeatsInRowMap(rows, 3).isEmpty());
        }

        @Test
        void emptyInput_ReturnsEmpty() {
            assertTrue(programOrderService.matchAdjacentSeatsInRowMap(new LinkedHashMap<>(), 2).isEmpty());
        }
    }

    // ==================== P1: createNew (V1) ====================

    @Nested
    class CreateNew {

        @Test
        void success_WithSeatSelection() {
            ProgramOrderCreateDto dto = createDtoWithSeats(2);

            when(programShowTimeService.getShowTime(PROGRAM_ID))
                    .thenReturn(createShowTime());
            when(ticketCategoryService.listTicketCategoryByProgramId(eq(PROGRAM_ID), any()))
                    .thenReturn(List.of(createTicketCategory(TICKET_CATEGORY_ID)));
            when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
                    .thenReturn(List.of(createSeatVo(50L, 1, 1, TICKET_CATEGORY_ID)));
            Map<String, Long> remainMap = new HashMap<>();
            remainMap.put(String.valueOf(TICKET_CATEGORY_ID), 100L);
            when(ticketCategoryService.getRedisRemainNumber(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(remainMap);
            when(uidGenerator.getUid()).thenReturn(888L, 12345L);

            List<PurchaseSeat> purchaseSeats = Arrays.asList(
                    createPurchaseSeat(50L, 2000L, TICKET_CATEGORY_ID),
                    createPurchaseSeat(51L, 2001L, TICKET_CATEGORY_ID));
            ProgramCacheCreateOrderData luaResult = new ProgramCacheCreateOrderData();
            luaResult.setCode(BaseCode.SUCCESS.getCode());
            luaResult.setPurchaseSeatList(purchaseSeats);
            when(programCacheCreateOrderOperate.programCacheOperate(anyList(), any()))
                    .thenReturn(luaResult);

            when(programService.getProgramAndShowLocalOnly(PROGRAM_ID))
                    .thenReturn(createProgramVo());
            when(orderClient.create(any(OrderCreateDto.class)))
                    .thenReturn(ApiResponse.ok("2024001"));

            String result = programOrderService.createNew(dto, ProgramOrderVersion.V1_VERSION.getValue());

            assertNotNull(result);
            assertEquals("2024001", result);
            verify(delayOrderCancelSend).sendMessage(any(DelayOrderCancelDto.class));
        }
    }

    // ==================== P1: createNewAsyncAfterLock (V2) ====================

    @Nested
    class CreateNewAsync {

        @Test
        void success_SendsKafkaAndReturnsOrderNumber() {
            ProgramOrderCreateDto dto = createDtoWithSeats(1);

            when(programShowTimeService.getShowTime(PROGRAM_ID))
                    .thenReturn(createShowTime());
            when(ticketCategoryService.listTicketCategoryByProgramId(eq(PROGRAM_ID), any()))
                    .thenReturn(List.of(createTicketCategory(TICKET_CATEGORY_ID)));
            when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
                    .thenReturn(List.of(createSeatVo(50L, 1, 1, TICKET_CATEGORY_ID)));
            Map<String, Long> remainMap = new HashMap<>();
            remainMap.put(String.valueOf(TICKET_CATEGORY_ID), 100L);
            when(ticketCategoryService.getRedisRemainNumber(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(remainMap);
            when(uidGenerator.getUid()).thenReturn(888L, 12345L);

            List<PurchaseSeat> purchaseSeats = List.of(createPurchaseSeat(50L, 2000L, TICKET_CATEGORY_ID));
            ProgramCacheCreateOrderData luaResult = new ProgramCacheCreateOrderData();
            luaResult.setCode(BaseCode.SUCCESS.getCode());
            luaResult.setPurchaseSeatList(purchaseSeats);
            when(programCacheCreateOrderOperate.programCacheOperate(anyList(), any()))
                    .thenReturn(luaResult);

            when(programService.getProgramAndShowLocalOnly(PROGRAM_ID))
                    .thenReturn(createProgramVo());

            RecordMetadata mockMetadata = new RecordMetadata(new org.apache.kafka.common.TopicPartition("topic", 0), 0L, 0, 0L, 0, 0);
            SendResult mockSendResult = mock(SendResult.class);
            when(mockSendResult.getRecordMetadata()).thenReturn(mockMetadata);
            doAnswer(invocation -> {
                SuccessCallback callback = invocation.getArgument(1);
                if (callback != null) {
                    callback.onSuccess(mockSendResult);
                }
                return null;
            }).when(createOrderSend).sendMessage(anyString(), any(), any());

            String result = createV2Order(dto, ProgramOrderVersion.V2_VERSION.getValue());

            assertNotNull(result);
            verify(createOrderSend).sendMessage(anyString(), any(), any());
            verify(delayOrderCancelSend).sendMessage(any(DelayOrderCancelDto.class));
        }

        @Test
        void whenKafkaSendFails_RollsBackCacheAndThrows() {
            ProgramOrderCreateDto dto = createDtoWithSeats(1);

            when(programShowTimeService.getShowTime(PROGRAM_ID))
                    .thenReturn(createShowTime());
            when(ticketCategoryService.listTicketCategoryByProgramId(eq(PROGRAM_ID), any()))
                    .thenReturn(List.of(createTicketCategory(TICKET_CATEGORY_ID)));
            when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
                    .thenReturn(List.of(createSeatVo(50L, 1, 1, TICKET_CATEGORY_ID)));
            Map<String, Long> remainMap = new HashMap<>();
            remainMap.put(String.valueOf(TICKET_CATEGORY_ID), 100L);
            when(ticketCategoryService.getRedisRemainNumber(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(remainMap);
            when(uidGenerator.getUid()).thenReturn(888L, 12345L);

            List<PurchaseSeat> purchaseSeats = List.of(createPurchaseSeat(50L, 2000L, TICKET_CATEGORY_ID));
            ProgramCacheCreateOrderData luaResult = new ProgramCacheCreateOrderData();
            luaResult.setCode(BaseCode.SUCCESS.getCode());
            luaResult.setPurchaseSeatList(purchaseSeats);
            when(programCacheCreateOrderOperate.programCacheOperate(anyList(), any()))
                    .thenReturn(luaResult);
            when(programService.getProgramAndShowLocalOnly(PROGRAM_ID))
                    .thenReturn(createProgramVo());

            doAnswer(invocation -> {
                FailureCallback failureCallback = invocation.getArgument(2);
                failureCallback.onFailure(new RuntimeException("kafka down"));
                return null;
            }).when(createOrderSend).sendMessage(anyString(), any(), any());

            // 回滚守卫：发送失败回调先确认座位仍在锁定集合（PENDING 已回滚时跳过，避免余票二次回补）
            when(redisCache.multiGetForHash(any(), anyList(), any())).thenReturn(
                    List.of(createSeatVo(50L, 1, 1, TICKET_CATEGORY_ID)));

            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> createV2Order(dto, ProgramOrderVersion.V2_VERSION.getValue()));

            // Kafka 发送失败：回滚 Redis 缓存（释放已锁座位、恢复余票）
            verify(programCacheRollbackOperate).programCacheOperate(anyList(), any());
        }

        @Test
        void buildCreateOrderParamFailure_rollsBackLuaDeduction() {
            ProgramOrderCreateDto dto = createDtoWithSeats(1);

            when(programShowTimeService.getShowTime(PROGRAM_ID))
                    .thenReturn(createShowTime());
            when(ticketCategoryService.listTicketCategoryByProgramId(eq(PROGRAM_ID), any()))
                    .thenReturn(List.of(createTicketCategory(TICKET_CATEGORY_ID)));
            when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
                    .thenReturn(List.of(createSeatVo(50L, 1, 1, TICKET_CATEGORY_ID)));
            Map<String, Long> remainMap = new HashMap<>();
            remainMap.put(String.valueOf(TICKET_CATEGORY_ID), 100L);
            when(ticketCategoryService.getRedisRemainNumber(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(remainMap);
            when(uidGenerator.getUid()).thenReturn(888L, 12345L);

            List<PurchaseSeat> purchaseSeats = List.of(createPurchaseSeat(50L, 2000L, TICKET_CATEGORY_ID));
            ProgramCacheCreateOrderData luaResult = new ProgramCacheCreateOrderData();
            luaResult.setCode(BaseCode.SUCCESS.getCode());
            luaResult.setPurchaseSeatList(purchaseSeats);
            when(programCacheCreateOrderOperate.programCacheOperate(anyList(), any()))
                    .thenReturn(luaResult);

            // Lua 已成功扣减；构建订单参数时节目缓存缺失（复现 A 基线 40000 路径）
            when(programService.getProgramAndShowLocalOnly(PROGRAM_ID))
                    .thenThrow(new TicketFlowFrameException(BaseCode.PROGRAM_NOT_EXIST));

            assertThrows(TicketFlowFrameException.class,
                    () -> createV2Order(dto, ProgramOrderVersion.V2_VERSION.getValue()));

            // 必须回滚 Lua 已经扣掉的余票/座位，否则 1 张永久锁死
            verify(programCacheRollbackOperate).programCacheOperate(anyList(), any());
        }

        @Test
        void sendTimeout_DegradesToAcceptedAndWritesPending() {
            ProgramOrderCreateDto dto = createDtoWithSeats(1);

            when(programShowTimeService.getShowTime(PROGRAM_ID))
                    .thenReturn(createShowTime());
            when(ticketCategoryService.listTicketCategoryByProgramId(eq(PROGRAM_ID), any()))
                    .thenReturn(List.of(createTicketCategory(TICKET_CATEGORY_ID)));
            when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
                    .thenReturn(List.of(createSeatVo(50L, 1, 1, TICKET_CATEGORY_ID)));
            Map<String, Long> remainMap = new HashMap<>();
            remainMap.put(String.valueOf(TICKET_CATEGORY_ID), 100L);
            when(ticketCategoryService.getRedisRemainNumber(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(remainMap);
            when(uidGenerator.getUid()).thenReturn(888L, 12345L);

            List<PurchaseSeat> purchaseSeats = List.of(createPurchaseSeat(50L, 2000L, TICKET_CATEGORY_ID));
            ProgramCacheCreateOrderData luaResult = new ProgramCacheCreateOrderData();
            luaResult.setCode(BaseCode.SUCCESS.getCode());
            luaResult.setPurchaseSeatList(purchaseSeats);
            when(programCacheCreateOrderOperate.programCacheOperate(anyList(), any()))
                    .thenReturn(luaResult);
            when(programService.getProgramAndShowLocalOnly(PROGRAM_ID))
                    .thenReturn(createProgramVo());

            // sendMessage 永不回调成功/失败 → latch.await 超时 → 降级为已受理并写 PENDING
            doNothing().when(createOrderSend).sendMessage(anyString(), any(), any());

            ArgumentCaptor<RedisKeyBuild> pendingKeyCaptor = ArgumentCaptor.forClass(RedisKeyBuild.class);
            ArgumentCaptor<PendingOrder> pendingCaptor = ArgumentCaptor.forClass(PendingOrder.class);
            String result = createV2Order(dto, ProgramOrderVersion.V2_VERSION.getValue());

            assertNotNull(result);
            // 降级路径：写入 PENDING 待确认队列（不做缓存回滚，回滚由 A2 对账任务裁决）
            verify(redisCache).leftPushForList(pendingKeyCaptor.capture(), pendingCaptor.capture());
            assertEquals(RedisKeyBuild.createRedisKey(RedisKeyManage.ORDER_CREATE_PENDING, PROGRAM_ID),
                    pendingKeyCaptor.getValue());
            assertEquals(result, String.valueOf(pendingCaptor.getValue().getOrderCreateMq().getOrderNumber()));
            // 未走发送失败回滚路径
            verify(programCacheRollbackOperate, never()).programCacheOperate(anyList(), any());
        }
    }

    // ==================== P1: rollbackProgramCache ====================

    @Nested
    class UpdateProgramCacheDataResolution {

        @Test
        void withInvalidStatus_ThrowsException() throws Exception {
            List<SeatVo> seats = List.of(createSeatVo(1L, 1, 1, TICKET_CATEGORY_ID));

            java.lang.reflect.Method method = ProgramOrderService.class
                    .getDeclaredMethod("rollbackProgramCache",
                            Long.class, List.class, OrderStatus.class);
            method.setAccessible(true);
            java.lang.reflect.InvocationTargetException ex = assertThrows(java.lang.reflect.InvocationTargetException.class,
                    () -> method.invoke(programOrderService, PROGRAM_ID, seats, OrderStatus.PAY));
            assertInstanceOf(TicketFlowFrameException.class, ex.getCause());
            assertEquals(BaseCode.OPERATE_ORDER_STATUS_NOT_PERMIT.getCode(),
                    ((TicketFlowFrameException) ex.getCause()).getCode());
        }

        @Test
        void noPay_Success() throws Exception {
            List<SeatVo> seats = List.of(createSeatVo(1L, 1, 1, TICKET_CATEGORY_ID));

            java.lang.reflect.Method method = ProgramOrderService.class
                    .getDeclaredMethod("rollbackProgramCache",
                            Long.class, List.class, OrderStatus.class);
            method.setAccessible(true);
            method.invoke(programOrderService, PROGRAM_ID, seats, OrderStatus.NO_PAY);

            ArgumentCaptor<String[]> dataCaptor = ArgumentCaptor.forClass(String[].class);
            verify(programCacheRollbackOperate).programCacheOperate(anyList(), dataCaptor.capture());
            // 查不到演出时间（测试未 stub）时必须回退最短安全值，而不是抛异常或传 0
            assertEquals("1800", dataCaptor.getValue()[3]);
        }

        @Test
        void cancel_Success() throws Exception {
            SeatVo seat = createSeatVo(1L, 1, 1, TICKET_CATEGORY_ID);
            List<SeatVo> seats = List.of(seat);

            java.lang.reflect.Method method = ProgramOrderService.class
                    .getDeclaredMethod("rollbackProgramCache",
                            Long.class, List.class, OrderStatus.class);
            method.setAccessible(true);
            method.invoke(programOrderService, PROGRAM_ID, seats, OrderStatus.CANCEL);

            verify(programCacheRollbackOperate).programCacheOperate(anyList(), any());
        }
    }

    // ==================== P1: create (V1 sync) ====================

    @Nested
    class Create {

        @Test
        void withSeatSelection_Success() {
            ProgramOrderCreateDto dto = createDtoWithSeats(2);

            when(programShowTimeService.getShowTime(PROGRAM_ID))
                    .thenReturn(createShowTime());
            when(ticketCategoryService.listTicketCategoryByProgramId(eq(PROGRAM_ID), any()))
                    .thenReturn(List.of(createTicketCategory(TICKET_CATEGORY_ID)));

            SeatVo seatVo1 = createSeatVo(50L, 1, 1, TICKET_CATEGORY_ID);
            SeatVo seatVo2 = createSeatVo(51L, 1, 2, TICKET_CATEGORY_ID);
            when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
                    .thenReturn(List.of(seatVo1, seatVo2));
            Map<String, Long> remainMap = new HashMap<>();
            remainMap.put(String.valueOf(TICKET_CATEGORY_ID), 100L);
            when(ticketCategoryService.getRedisRemainNumber(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(remainMap);
            when(uidGenerator.getUid()).thenReturn(888L, 12345L);
            when(uidGenerator.getOrderNumber(USER_ID)).thenReturn(20240999L);

            List<PurchaseSeat> purchaseSeats = Arrays.asList(
                    createPurchaseSeat(50L, 2000L, TICKET_CATEGORY_ID),
                    createPurchaseSeat(51L, 2001L, TICKET_CATEGORY_ID));
            ProgramCacheCreateOrderData luaResult = new ProgramCacheCreateOrderData();
            luaResult.setCode(BaseCode.SUCCESS.getCode());
            luaResult.setPurchaseSeatList(purchaseSeats);
            when(programCacheCreateOrderOperate.programCacheOperate(anyList(), any()))
                    .thenReturn(luaResult);

            when(programService.getProgramAndShowLocalOnly(PROGRAM_ID))
                    .thenReturn(createProgramVo());
            when(orderClient.create(any(OrderCreateDto.class)))
                    .thenReturn(ApiResponse.ok("2024001"));

            String result = programOrderService.createNew(dto, ProgramOrderVersion.V1_VERSION.getValue());

            assertEquals("2024001", result);
            verify(delayOrderCancelSend).sendMessage(any(DelayOrderCancelDto.class));

            // 参数组装：主单字段、总价、逐购票人座位与票价信息
            ArgumentCaptor<OrderCreateDto> orderCaptor = ArgumentCaptor.forClass(OrderCreateDto.class);
            verify(orderClient).create(orderCaptor.capture());
            OrderCreateDto captured = orderCaptor.getValue();
            assertEquals(20240999L, captured.getOrderNumber());
            assertEquals(PROGRAM_ID, captured.getProgramId());
            assertEquals(USER_ID, captured.getUserId());
            assertEquals("颜人中「MOMENT\u207F」演唱会-北京站", captured.getProgramTitle());
            assertEquals("华熙LIVE", captured.getProgramPlace());
            assertEquals("https://picsum.photos/seed/yanrenzhong/800/400", captured.getProgramItemPicture());
            assertEquals(1, captured.getProgramPermitChooseSeat());
            assertEquals(new BigDecimal("200"), captured.getOrderPrice());
            assertEquals(ProgramOrderVersion.V1_VERSION.getValue(), captured.getOrderVersion());
            assertEquals(2, captured.getOrderTicketUserCreateDtoList().size());

            OrderTicketUserCreateDto firstTicketUser = captured.getOrderTicketUserCreateDtoList().get(0);
            assertEquals(20240999L, firstTicketUser.getOrderNumber());
            assertEquals(PROGRAM_ID, firstTicketUser.getProgramId());
            assertEquals(USER_ID, firstTicketUser.getUserId());
            assertEquals(2000L, firstTicketUser.getTicketUserId());
            assertEquals(50L, firstTicketUser.getSeatId());
            assertEquals("1排50列", firstTicketUser.getSeatInfo());
            assertEquals(TICKET_CATEGORY_ID, firstTicketUser.getTicketCategoryId());
            assertEquals(new BigDecimal("100"), firstTicketUser.getOrderPrice());

            OrderTicketUserCreateDto secondTicketUser = captured.getOrderTicketUserCreateDtoList().get(1);
            assertEquals(2001L, secondTicketUser.getTicketUserId());
            assertEquals(51L, secondTicketUser.getSeatId());
            assertEquals("1排51列", secondTicketUser.getSeatInfo());
            assertEquals(TICKET_CATEGORY_ID, secondTicketUser.getTicketCategoryId());
            assertEquals(new BigDecimal("100"), secondTicketUser.getOrderPrice());
        }

        @Test
        void whenRemainNumberInsufficient_ThrowsException() {
            ProgramOrderCreateDto dto = createDtoWithSeats(2);

            when(programShowTimeService.getShowTime(PROGRAM_ID))
                    .thenReturn(createShowTime());
            when(ticketCategoryService.listTicketCategoryByProgramId(eq(PROGRAM_ID), any()))
                    .thenReturn(List.of(createTicketCategory(TICKET_CATEGORY_ID)));

            SeatVo seatVo1 = createSeatVo(50L, 1, 1, TICKET_CATEGORY_ID);
            SeatVo seatVo2 = createSeatVo(51L, 1, 2, TICKET_CATEGORY_ID);
            when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
                    .thenReturn(List.of(seatVo1, seatVo2));
            Map<String, Long> remainMap = new HashMap<>();
            remainMap.put(String.valueOf(TICKET_CATEGORY_ID), 1L);
            when(ticketCategoryService.getRedisRemainNumber(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(remainMap);
            when(uidGenerator.getUid()).thenReturn(888L);

            ProgramCacheCreateOrderData luaResult = new ProgramCacheCreateOrderData();
            luaResult.setCode(BaseCode.TICKET_REMAIN_NUMBER_NOT_SUFFICIENT.getCode());
            when(programCacheCreateOrderOperate.programCacheOperate(anyList(), any()))
                    .thenReturn(luaResult);

            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> programOrderService.createNew(dto, ProgramOrderVersion.V1_VERSION.getValue()));
            assertEquals(BaseCode.TICKET_REMAIN_NUMBER_NOT_SUFFICIENT.getCode(), ex.getCode());
        }

        @Test
        void whenPriceMismatch_ThrowsException() {
            ProgramOrderCreateDto dto = createDtoWithSeats(1);

            when(programShowTimeService.getShowTime(PROGRAM_ID))
                    .thenReturn(createShowTime());
            when(ticketCategoryService.listTicketCategoryByProgramId(eq(PROGRAM_ID), any()))
                    .thenReturn(List.of(createTicketCategory(TICKET_CATEGORY_ID)));

            SeatVo seatVo = createSeatVo(50L, 1, 1, TICKET_CATEGORY_ID);
            when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
                    .thenReturn(List.of(seatVo));
            Map<String, Long> remainMap = new HashMap<>();
            remainMap.put(String.valueOf(TICKET_CATEGORY_ID), 100L);
            when(ticketCategoryService.getRedisRemainNumber(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(remainMap);
            when(uidGenerator.getUid()).thenReturn(888L);

            ProgramCacheCreateOrderData luaResult = new ProgramCacheCreateOrderData();
            luaResult.setCode(BaseCode.PRICE_ERROR.getCode());
            when(programCacheCreateOrderOperate.programCacheOperate(anyList(), any()))
                    .thenReturn(luaResult);

            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> programOrderService.createNew(dto, ProgramOrderVersion.V1_VERSION.getValue()));
            assertEquals(BaseCode.PRICE_ERROR.getCode(), ex.getCode());
        }

        @Test
        void whenOrderClientFails_RollsBackCache() {
            ProgramOrderCreateDto dto = createDtoWithSeats(1);

            when(programShowTimeService.getShowTime(PROGRAM_ID))
                    .thenReturn(createShowTime());
            when(ticketCategoryService.listTicketCategoryByProgramId(eq(PROGRAM_ID), any()))
                    .thenReturn(List.of(createTicketCategory(TICKET_CATEGORY_ID)));

            SeatVo seatVo = createSeatVo(50L, 1, 1, TICKET_CATEGORY_ID);
            when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
                    .thenReturn(List.of(seatVo));
            Map<String, Long> remainMap = new HashMap<>();
            remainMap.put(String.valueOf(TICKET_CATEGORY_ID), 100L);
            when(ticketCategoryService.getRedisRemainNumber(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(remainMap);
            when(uidGenerator.getUid()).thenReturn(888L, 12345L);

            List<PurchaseSeat> purchaseSeats = List.of(createPurchaseSeat(50L, 2000L, TICKET_CATEGORY_ID));
            ProgramCacheCreateOrderData luaResult = new ProgramCacheCreateOrderData();
            luaResult.setCode(BaseCode.SUCCESS.getCode());
            luaResult.setPurchaseSeatList(purchaseSeats);
            when(programCacheCreateOrderOperate.programCacheOperate(anyList(), any()))
                    .thenReturn(luaResult);
            when(programService.getProgramAndShowLocalOnly(PROGRAM_ID))
                    .thenReturn(createProgramVo());
            when(orderClient.create(any(OrderCreateDto.class)))
                    .thenReturn(ApiResponse.error("创建订单失败"));

            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> programOrderService.createNew(dto, ProgramOrderVersion.V1_VERSION.getValue()));

            // Lua 扣减成功后 RPC 失败，仅触发一次补偿回滚（无校验 Lua 回补 CANCEL）
            verify(programCacheRollbackOperate).programCacheOperate(anyList(), any());
        }

        @Test
        void whenBuyerCountExceedsSeatCount_ThrowsSeatNotExist() {
            ProgramOrderCreateDto dto = createDtoWithSeats(2);
            // 购票人 2 个但 Lua 只返回 1 个座位：V1 按索引取座位应抛业务异常而非 IOOBE
            dto.getTicketUserIdList().clear();
            dto.getTicketUserIdList().addAll(List.of(2000L, 2001L));

            when(programShowTimeService.getShowTime(PROGRAM_ID))
                    .thenReturn(createShowTime());
            when(ticketCategoryService.listTicketCategoryByProgramId(eq(PROGRAM_ID), any()))
                    .thenReturn(List.of(createTicketCategory(TICKET_CATEGORY_ID)));
            when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
                    .thenReturn(List.of(createSeatVo(50L, 1, 1, TICKET_CATEGORY_ID)));
            Map<String, Long> remainMap = new HashMap<>();
            remainMap.put(String.valueOf(TICKET_CATEGORY_ID), 100L);
            when(ticketCategoryService.getRedisRemainNumber(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(remainMap);
            when(uidGenerator.getUid()).thenReturn(888L, 12345L);

            List<PurchaseSeat> purchaseSeats = List.of(createPurchaseSeat(50L, 2000L, TICKET_CATEGORY_ID));
            ProgramCacheCreateOrderData luaResult = new ProgramCacheCreateOrderData();
            luaResult.setCode(BaseCode.SUCCESS.getCode());
            luaResult.setPurchaseSeatList(purchaseSeats);
            when(programCacheCreateOrderOperate.programCacheOperate(anyList(), any()))
                    .thenReturn(luaResult);

            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> programOrderService.createNew(dto, ProgramOrderVersion.V1_VERSION.getValue()));
            assertEquals(BaseCode.SEAT_NOT_EXIST.getCode(), ex.getCode());
        }
    }

    // ==================== P2: createProgramRecordTask ====================

    @Nested
    class CreateProgramRecordTask {

        @Test
        void 验证对账记录线程池为ContextAwareThreadPoolExecutor且拒绝策略为CallerRunsPolicy() throws Exception {
            java.lang.reflect.Field field = ProgramOrderService.class.getDeclaredField("PROGRAM_RECORD_TASK_EXECUTOR");
            field.setAccessible(true);
            java.util.concurrent.ThreadPoolExecutor executor = (java.util.concurrent.ThreadPoolExecutor) field.get(null);
            assertInstanceOf(com.ticketflow.base.ContextAwareThreadPoolExecutor.class, executor);
            assertInstanceOf(java.util.concurrent.ThreadPoolExecutor.CallerRunsPolicy.class, executor.getRejectedExecutionHandler());
        }

        @Test
        void success_InsertsRecord() {
            when(uidGenerator.getUid()).thenReturn(999L);

            programOrderService.createProgramRecordTask(PROGRAM_ID);

            ArgumentCaptor<ProgramRecordTask> captor = ArgumentCaptor.forClass(ProgramRecordTask.class);
            verify(programRecordTaskMapper).insert(captor.capture());
            assertEquals(PROGRAM_ID, captor.getValue().getProgramId());
            assertEquals(999L, captor.getValue().getId().longValue());
        }
    }
}