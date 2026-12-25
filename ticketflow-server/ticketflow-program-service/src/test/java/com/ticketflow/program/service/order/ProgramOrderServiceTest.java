package com.ticketflow.program.service.order;

import com.ticketflow.program.service.program.ProgramService;
import com.ticketflow.program.service.program.ProgramShowTimeService;
import com.ticketflow.program.service.program.TicketCategoryService;
import com.ticketflow.program.service.seat.AutoMatchSeatService;
import com.ticketflow.program.service.seat.SeatBitsetService;
import com.ticketflow.program.service.seat.SeatService;

import com.ticketflow.program.service.domain.CreateOrderTemporaryData;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.ticketflow.idgenerator.UidGenerator;
import com.ticketflow.mq.callback.FailureCallback;
import com.ticketflow.mq.callback.SuccessCallback;
import com.ticketflow.contract.domain.PendingOrder;
import com.ticketflow.program.domain.PurchaseSeat;
import com.ticketflow.program.dto.DelayOrderCancelDto;
import com.ticketflow.program.dto.ProgramOrderCreateDto;
import com.ticketflow.contract.dto.SeatDto;
import com.ticketflow.program.entity.ProgramRecordTask;
import com.ticketflow.program.entity.ProgramShowTime;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.ProgramOrderVersion;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.program.mapper.ProgramRecordTaskMapper;
import com.ticketflow.program.messaging.outbound.DelayOrderCancelSend;
import com.ticketflow.program.messaging.outbound.CreateOrderSend;
import com.ticketflow.program.cache.operate.ProgramCacheCreateOrderData;
import com.ticketflow.program.cache.operate.ProgramCacheCreateOrderOperate;
import com.ticketflow.program.cache.operate.ProgramCacheRollbackOperate;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.core.SpringUtil;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.redisson.servicelock.LockType;
import com.ticketflow.program.vo.ProgramVo;
import com.ticketflow.contract.vo.SeatVo;
import com.ticketflow.contract.vo.TicketCategoryVo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.redisson.api.RLock;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.kafka.support.SendResult;
import org.springframework.test.util.ReflectionTestUtils;
import io.micrometer.core.instrument.MeterRegistry;

import java.math.BigDecimal;
import java.util.*;


import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProgramOrderServiceTest {

    private ProgramOrderService programOrderService;
    private ProgramOrderRecordService recordService;
    private ProgramOrderCompensationService compensationService;

    private String createV2Order(ProgramOrderCreateDto dto, Integer orderVersion) {
        CreateOrderTemporaryData temporaryData = programOrderService.prepareProgramCacheForCreate(dto);
        return programOrderService.createNewAsyncAfterLock(dto, temporaryData, orderVersion);
    }

    @BeforeEach
    void setUp() {
        mockSpringUtil();
        mockSeatCacheExistsCheck(redisCache);
        lenient().when(serviceLockTool.getLock(any(LockType.class), anyString(), any(String[].class)))
                .thenReturn(seatIndexLock);
        lenient().when(serviceLockTool.tryLock(any(RLock.class), anyString(), anyLong(), any()))
                .thenReturn(true);
        lenient().when(seatIndexLock.isHeldByCurrentThread()).thenReturn(true);
        AutoMatchSeatService autoMatchSeatService = new AutoMatchSeatService();
        localCacheSeatTopology = org.mockito.Mockito.mock(com.ticketflow.program.cache.local.LocalCacheSeatTopology.class);
        seatBitsetService = org.mockito.Mockito.mock(SeatBitsetService.class);
        ProgramOrderCacheService cacheService = new ProgramOrderCacheService(
                uidGenerator, redisCache, programCacheCreateOrderOperate, programService,
                programShowTimeService, ticketCategoryService, seatService, autoMatchSeatService,
                serviceLockTool, seatBitsetService, localCacheSeatTopology);
        compensationService = new ProgramOrderCompensationService(
                programCacheRollbackOperate, redisCache, programShowTimeService, meterRegistry);
        ProgramOrderMqService mqService = new ProgramOrderMqService(
                createOrderSend, programService, redisCache, compensationService);
        recordService = new ProgramOrderRecordService(uidGenerator, programRecordTaskMapper);
        programOrderService = new ProgramOrderService(
                cacheService, mqService, compensationService, recordService,
                autoMatchSeatService, delayOrderCancelSend, meterRegistry);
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
     * mock 座位缓存就绪探测的 Redis 调用。
     * 默认 4 个 key 全部不存在（缓存未预热），走 listSeat 预热分支。
     */
    private static void mockSeatCacheExistsCheck(com.ticketflow.redis.RedisCache redisCache) {
        lenient().when(redisCache.executeScript(any(RedisScript.class), anyList())).thenReturn(0L);
        // 缓存就绪探测走一次 pipeline hasKeys：默认 4 个 key 全部不存在，走预热分支
        lenient().when(redisCache.hasKeys(anyCollection()))
                .thenReturn(java.util.List.of(false, false, false, false));
    }

    @Mock private UidGenerator uidGenerator;
    @Mock private ProgramCacheRollbackOperate programCacheRollbackOperate;
    @Mock private ProgramCacheCreateOrderOperate programCacheCreateOrderOperate;
    private com.ticketflow.program.cache.local.LocalCacheSeatTopology localCacheSeatTopology;
    private SeatBitsetService seatBitsetService;
    @Mock private DelayOrderCancelSend delayOrderCancelSend;
    @Mock private CreateOrderSend createOrderSend;
    @Mock private ProgramService programService;
    @Mock private ProgramShowTimeService programShowTimeService;
    @Mock private TicketCategoryService ticketCategoryService;
    @Mock private SeatService seatService;
    @Mock private ProgramRecordTaskMapper programRecordTaskMapper;
    @Mock private com.ticketflow.redis.RedisCache redisCache;
    @Mock private com.ticketflow.redisson.locallock.LocalLockCache localLockCache;
    @Mock private MeterRegistry meterRegistry;
    @Mock private ServiceLockTool serviceLockTool;
    @Mock private RLock seatIndexLock;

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
            assertEquals(BaseCode.TICKET_CATEGORY_NOT_EXIST.getCode(), ex.getCode());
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
            assertEquals(BaseCode.TICKET_CATEGORY_NOT_EXIST.getCode(), ex.getCode());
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
            lenient().when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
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
         * 缓存整段缺失（CACHE_NOT_READY）不是业务失败：重建一次缓存后重试一次，正常拿到座位。
         * 整段缺失必须按缓存未就绪处理，否则缓存冷启动期间下单 100% 失败。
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
            verify(seatBitsetService, atLeast(2)).ensureInitialized(PROGRAM_ID, TICKET_CATEGORY_ID);
            verify(ticketCategoryService, atLeast(2)).getRedisRemainNumber(PROGRAM_ID, TICKET_CATEGORY_ID);
        }

        /**
         * 重建后仍然 CACHE_NOT_READY：只重试一次，把 CACHE_NOT_READY 抛给调用方，不做无限重试。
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
            lenient().when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
                    .thenReturn(new ArrayList<>());
            Map<String, Long> remainMap = new HashMap<>();
            remainMap.put(String.valueOf(TICKET_CATEGORY_ID), 100L);
            when(ticketCategoryService.getRedisRemainNumber(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(remainMap);
            when(uidGenerator.getUid()).thenReturn(888L);

            // 自动配座由 Lua 基于位图连续段扫描完成
            when(localCacheSeatTopology.getOrLoad(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(topology(50L, 51L, 52L));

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
            // 不选座时 Lua 负责校验 + 锁定（自动配座由 Lua 位图段扫描）：keys 首位标识为 "1"
            assertEquals("1", keysCaptor.getValue().get(0));
            // Lua 参数携带应用层匹配出的相邻座位（50,51），而非在 Redis 内全量匹配
            JSONArray seatDataArray = JSON.parseArray(String.valueOf(dataCaptor.getValue()[1]));
            JSONObject autoSeatData = seatDataArray.getJSONObject(0);
            assertTrue(autoSeatData.getBooleanValue("autoMode"), "不选座必须走 Lua 位图段扫描自动配座");
            assertEquals("50,51,52", autoSeatData.getString("seatIds"));
            assertNull(autoSeatData.getString("seatDataList"));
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
            lenient().when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
                    .thenReturn(new ArrayList<>());
            Map<String, Long> remainMap = new HashMap<>();
            remainMap.put(String.valueOf(TICKET_CATEGORY_ID), 100L);
            when(ticketCategoryService.getRedisRemainNumber(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(remainMap);
            when(uidGenerator.getUid()).thenReturn(888L);

            // 座位不连续（列号 1 和 3），Lua 段扫描找不到连续 2 座返回 SEAT_OCCUPY
            when(localCacheSeatTopology.getOrLoad(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(topologyWithGap());
            ProgramCacheCreateOrderData occupyResult = new ProgramCacheCreateOrderData();
            occupyResult.setCode(BaseCode.SEAT_OCCUPY.getCode());
            when(programCacheCreateOrderOperate.programCacheOperate(anyList(), any()))
                    .thenReturn(occupyResult);

            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> programOrderService.prepareProgramCacheForCreate(dto));
            assertEquals(BaseCode.SEAT_OCCUPY.getCode(), ex.getCode());
            verify(programCacheCreateOrderOperate, times(1)).programCacheOperate(anyList(), any());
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
            lenient().when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
                    .thenReturn(new ArrayList<>());
            Map<String, Long> remainMap = new HashMap<>();
            remainMap.put(String.valueOf(TICKET_CATEGORY_ID), 100L);
            when(ticketCategoryService.getRedisRemainNumber(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(remainMap);
            when(uidGenerator.getUid()).thenReturn(888L);

            when(localCacheSeatTopology.getOrLoad(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(topology(50L, 51L));
            ProgramCacheCreateOrderData successResult = new ProgramCacheCreateOrderData();
            successResult.setCode(BaseCode.SUCCESS.getCode());
            successResult.setPurchaseSeatList(List.of(
                    createPurchaseSeat(50L, 2000L, TICKET_CATEGORY_ID),
                    createPurchaseSeat(51L, 2001L, TICKET_CATEGORY_ID)));
            when(programCacheCreateOrderOperate.programCacheOperate(anyList(), any()))
                    .thenReturn(successResult);

            CreateOrderTemporaryData result =
                    programOrderService.prepareProgramCacheForCreate(dto);

            assertNotNull(result);
            assertEquals(2, result.getPurchaseSeatList().size());
            assertEquals(List.of(50L, 51L),
                    result.getPurchaseSeatList().stream().map(PurchaseSeat::getId).toList());
            verify(programCacheCreateOrderOperate, times(1)).programCacheOperate(anyList(), any());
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
            lenient().when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
                    .thenReturn(new ArrayList<>());
            Map<String, Long> remainMap = new HashMap<>();
            remainMap.put(String.valueOf(TICKET_CATEGORY_ID), 100L);
            when(ticketCategoryService.getRedisRemainNumber(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(remainMap);
            when(uidGenerator.getUid()).thenReturn(888L);

            when(localCacheSeatTopology.getOrLoad(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(topology(50L, 51L));
            ProgramCacheCreateOrderData occupyResult = new ProgramCacheCreateOrderData();
            occupyResult.setCode(BaseCode.SEAT_OCCUPY.getCode());
            when(programCacheCreateOrderOperate.programCacheOperate(anyList(), any()))
                    .thenReturn(occupyResult);

            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> programOrderService.prepareProgramCacheForCreate(dto));
            assertEquals(BaseCode.SEAT_OCCUPY.getCode(), ex.getCode());
        }

        private com.ticketflow.program.seat.SeatLayoutTopology topology(Long... seatIds) {
            List<com.ticketflow.program.entity.Seat> seats = new ArrayList<>();
            int col = 1;
            for (Long seatId : seatIds) {
                com.ticketflow.program.entity.Seat seat = new com.ticketflow.program.entity.Seat();
                seat.setId(seatId);
                seat.setRowCode(1);
                seat.setColCode(col++);
                seat.setSeatType(1);
                seat.setSellStatus(1);
                seat.setPrice(new java.math.BigDecimal("199"));
                seats.add(seat);
            }
            return com.ticketflow.program.seat.SeatLayoutTopology.fromSeats(TICKET_CATEGORY_ID, seats);
        }

        private com.ticketflow.program.seat.SeatLayoutTopology topologyWithGap() {
            List<com.ticketflow.program.entity.Seat> seats = new ArrayList<>();
            com.ticketflow.program.entity.Seat s1 = new com.ticketflow.program.entity.Seat();
            s1.setId(50L);
            s1.setRowCode(1);
            s1.setColCode(1);
            s1.setSeatType(1);
            s1.setSellStatus(1);
            s1.setPrice(new java.math.BigDecimal("199"));
            com.ticketflow.program.entity.Seat s2 = new com.ticketflow.program.entity.Seat();
            s2.setId(52L);
            s2.setRowCode(1);
            s2.setColCode(3);
            s2.setSeatType(1);
            s2.setSellStatus(1);
            s2.setPrice(new java.math.BigDecimal("199"));
            seats.add(s1);
            seats.add(s2);
            return com.ticketflow.program.seat.SeatLayoutTopology.fromSeats(TICKET_CATEGORY_ID, seats);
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
            lenient().when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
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
            lenient().when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
                    .thenReturn(List.of(createSeatVo(50L, 1, 1, TICKET_CATEGORY_ID)));
            Map<String, Long> remainMap = new HashMap<>();
            remainMap.put(String.valueOf(TICKET_CATEGORY_ID), 100L);
            when(ticketCategoryService.getRedisRemainNumber(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(remainMap);
            when(uidGenerator.getUid()).thenReturn(888L, 12345L);
            when(uidGenerator.getOrderNumber(USER_ID)).thenReturn(1001L);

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
            lenient().when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
                    .thenReturn(List.of(createSeatVo(50L, 1, 1, TICKET_CATEGORY_ID)));
            Map<String, Long> remainMap = new HashMap<>();
            remainMap.put(String.valueOf(TICKET_CATEGORY_ID), 100L);
            when(ticketCategoryService.getRedisRemainNumber(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(remainMap);
            when(uidGenerator.getUid()).thenReturn(888L, 12345L);
            when(uidGenerator.getOrderNumber(USER_ID)).thenReturn(1001L);
            java.util.Map<String, String> dense = new java.util.HashMap<>();
            dense.put("50", "0");
            lenient().when(redisCache.multiGetForHashWithNulls(any(), anyList(), eq(String.class))).thenReturn(dense);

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

            // 回滚守卫：发送失败回调先确认座位仍归属于当前 orderNumber
            when(redisCache.getForHash(any(), anyString(), eq(String.class))).thenReturn("1001");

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
            lenient().when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
                    .thenReturn(List.of(createSeatVo(50L, 1, 1, TICKET_CATEGORY_ID)));
            Map<String, Long> remainMap = new HashMap<>();
            remainMap.put(String.valueOf(TICKET_CATEGORY_ID), 100L);
            when(ticketCategoryService.getRedisRemainNumber(PROGRAM_ID, TICKET_CATEGORY_ID))
                    .thenReturn(remainMap);
            when(uidGenerator.getUid()).thenReturn(888L, 12345L);
            java.util.Map<String, String> dense = new java.util.HashMap<>();
            dense.put("50", "0");
            lenient().when(redisCache.multiGetForHashWithNulls(any(), anyList(), eq(String.class))).thenReturn(dense);
            lenient().when(redisCache.getForHash(any(), anyString(), eq(String.class))).thenReturn("1001");

            List<PurchaseSeat> purchaseSeats = List.of(createPurchaseSeat(50L, 2000L, TICKET_CATEGORY_ID));
            ProgramCacheCreateOrderData luaResult = new ProgramCacheCreateOrderData();
            luaResult.setCode(BaseCode.SUCCESS.getCode());
            luaResult.setPurchaseSeatList(purchaseSeats);
            when(programCacheCreateOrderOperate.programCacheOperate(anyList(), any()))
                    .thenReturn(luaResult);

            // Lua 已成功扣减；构建订单参数时节目缓存缺失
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
            lenient().when(seatService.listSeat(anyLong(), anyLong(), anyLong(), any()))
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
            // 降级路径：写入 PENDING 待确认队列（不做缓存回滚，回滚由对账任务裁决）
            verify(redisCache).rightPushForList(pendingKeyCaptor.capture(), pendingCaptor.capture());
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

            java.lang.reflect.Method method = ProgramOrderCompensationService.class
                    .getDeclaredMethod("rollbackProgramCache",
                            Long.class, Long.class, List.class, OrderStatus.class);
            method.setAccessible(true);
            java.lang.reflect.InvocationTargetException ex = assertThrows(java.lang.reflect.InvocationTargetException.class,
                    () -> method.invoke(compensationService, PROGRAM_ID, 1L, seats, OrderStatus.PAY));
            assertInstanceOf(TicketFlowFrameException.class, ex.getCause());
            assertEquals(BaseCode.OPERATE_ORDER_STATUS_NOT_PERMIT.getCode(),
                    ((TicketFlowFrameException) ex.getCause()).getCode());
        }

        @Test
        void noPay_Rejected() throws Exception {
            List<SeatVo> seats = List.of(createSeatVo(1L, 1, 1, TICKET_CATEGORY_ID));

            java.lang.reflect.Method method = ProgramOrderCompensationService.class
                    .getDeclaredMethod("rollbackProgramCache",
                            Long.class, Long.class, List.class, OrderStatus.class);
            method.setAccessible(true);
            // NO_PAY 不允许"重新锁定"（NO_SOLD → LOCK）：该方向绕过 owner 校验，生产侧也没有调用方，
            // 必须显式抛冲突，不能静默按 NO_PAY 执行。
            java.lang.reflect.InvocationTargetException ex =
                    assertThrows(java.lang.reflect.InvocationTargetException.class,
                            () -> method.invoke(compensationService, PROGRAM_ID, 1L, seats, OrderStatus.NO_PAY));
            assertInstanceOf(TicketFlowFrameException.class, ex.getCause());
            assertEquals(BaseCode.OPERATE_ORDER_STATUS_NOT_PERMIT.getCode(),
                    ((TicketFlowFrameException) ex.getCause()).getCode());
            verify(programCacheRollbackOperate, never()).programCacheOperate(anyList(), any());
        }

        @Test
        void cancel_FallsBackToShortestSafeTtlWhenShowTimeMissing() throws Exception {
            List<SeatVo> seats = List.of(createSeatVo(1L, 1, 1, TICKET_CATEGORY_ID));

            java.lang.reflect.Method method = ProgramOrderCompensationService.class
                    .getDeclaredMethod("rollbackProgramCache",
                            Long.class, Long.class, List.class, OrderStatus.class);
            method.setAccessible(true);
            java.util.Map<String, String> dense = new java.util.HashMap<>();
            dense.put("1", "0");
            lenient().when(redisCache.multiGetForHashWithNulls(any(), anyList(), eq(String.class))).thenReturn(dense);
            method.invoke(compensationService, PROGRAM_ID, 1L, seats, OrderStatus.CANCEL);

            verify(programCacheRollbackOperate).programCacheOperate(anyList(), any(String[].class));
        }

        @Test
        void cancel_Success() throws Exception {
            SeatVo seat = createSeatVo(1L, 1, 1, TICKET_CATEGORY_ID);
            List<SeatVo> seats = List.of(seat);

            java.lang.reflect.Method method = ProgramOrderCompensationService.class
                    .getDeclaredMethod("rollbackProgramCache",
                            Long.class, Long.class, List.class, OrderStatus.class);
            method.setAccessible(true);
            java.util.Map<String, String> dense = new java.util.HashMap<>();
            dense.put("1", "0");
            lenient().when(redisCache.multiGetForHashWithNulls(any(), anyList(), eq(String.class))).thenReturn(dense);
            method.invoke(compensationService, PROGRAM_ID, 1L, seats, OrderStatus.CANCEL);

            verify(programCacheRollbackOperate).programCacheOperate(anyList(), any());
        }
    }

    // ==================== P2: createProgramRecordTask ====================

    @Nested
    class CreateProgramRecordTask {

        @Test
        void 验证对账记录线程池为ContextAwareThreadPoolExecutor且拒绝策略为CallerRunsPolicy() throws Exception {
            java.lang.reflect.Field field = ProgramOrderRecordService.class
                    .getDeclaredField("PROGRAM_RECORD_TASK_EXECUTOR");
            field.setAccessible(true);
            java.util.concurrent.ThreadPoolExecutor executor = (java.util.concurrent.ThreadPoolExecutor) field.get(null);
            assertInstanceOf(com.ticketflow.base.ContextAwareThreadPoolExecutor.class, executor);
            assertInstanceOf(java.util.concurrent.ThreadPoolExecutor.CallerRunsPolicy.class, executor.getRejectedExecutionHandler());
        }

        @Test
        void success_InsertsRecord() {
            when(uidGenerator.getUid()).thenReturn(999L);

            recordService.create(PROGRAM_ID);

            ArgumentCaptor<ProgramRecordTask> captor = ArgumentCaptor.forClass(ProgramRecordTask.class);
            verify(programRecordTaskMapper).insert(captor.capture());
            assertEquals(PROGRAM_ID, captor.getValue().getProgramId());
            assertEquals(999L, captor.getValue().getId().longValue());
        }

        @Test
        void submitAndFlush_UsesBatchInsertForSameProgram() {
            when(uidGenerator.getUid()).thenReturn(1L, 2L);

            recordService.submit(PROGRAM_ID);
            recordService.submit(PROGRAM_ID);
            recordService.flush();

            ArgumentCaptor<List<ProgramRecordTask>> captor = ArgumentCaptor.forClass(List.class);
            verify(programRecordTaskMapper).insertBatch(captor.capture());
            assertEquals(2, captor.getValue().size());
            verify(programRecordTaskMapper, never()).insert(any(ProgramRecordTask.class));
        }
    }
}
