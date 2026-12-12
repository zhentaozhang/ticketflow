package com.ticketflow.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.core.metadata.IPage;

import com.ticketflow.client.BaseDataClient;
import com.ticketflow.common.ApiResponse;
import com.ticketflow.dto.ProgramListDto;
import com.ticketflow.dto.ProgramOperateDataDto;
import com.ticketflow.dto.ProgramPageListDto;
import com.ticketflow.dto.ProgramRecommendListDto;
import com.ticketflow.dto.ReduceRemainNumberDto;
import com.ticketflow.dto.TicketCategoryCountDto;
import com.ticketflow.entity.Program;
import com.ticketflow.entity.ProgramCategory;
import com.ticketflow.entity.ProgramJoinShowTime;
import com.ticketflow.entity.ProgramShowTime;
import com.ticketflow.entity.OrderLockRecord;
import com.ticketflow.entity.Seat;
import com.ticketflow.entity.TicketCategoryAggregate;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.ProgramOrderVersion;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.composite.CompositeContainer;
import com.ticketflow.mapper.ProgramCategoryMapper;
import com.ticketflow.mapper.ProgramMapper;
import com.ticketflow.mapper.ProgramShowTimeMapper;
import com.ticketflow.mapper.OrderLockRecordMapper;
import com.ticketflow.mapper.SeatMapper;
import com.ticketflow.mapper.TicketCategoryMapper;
import com.ticketflow.page.PageVo;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.service.enums.ProgramTimeType;
import com.ticketflow.service.enums.OrderLockStatus;
import com.ticketflow.search.ProgramEs;
import com.ticketflow.util.DateUtils;
import com.ticketflow.vo.AreaVo;
import com.ticketflow.vo.ProgramHomeVo;
import com.ticketflow.vo.ProgramListVo;
import com.ticketflow.vo.ProgramVo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.apache.ibatis.builder.MapperBuilderAssistant;

import java.math.BigDecimal;
import java.util.Date;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.ticketflow.util.DateUtils.FORMAT_DATE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import com.ticketflow.mapper.ProgramGroupMapper;
import com.ticketflow.client.UserClient;
import com.ticketflow.client.OrderClient;
import com.ticketflow.cache.LocalCacheProgram;
import com.ticketflow.cache.LocalCacheProgramGroup;
import com.ticketflow.cache.LocalCacheProgramCategory;
import com.ticketflow.cache.LocalCacheProgramShowTime;
import com.ticketflow.cache.LocalCacheTicketCategory;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.redis.stream.RedisStreamPushHandler;

/**
 * ProgramService 事务核心方法测试：
 * 1. operateSeatLockAndTicketCategoryRemainNumber：抢票时锁定座位 + 扣减余票（防超卖）
 * 2. operateProgramData：支付/取消时座位状态流转（V1 乐观 / V2 悲观 LOCK 校验）+ 库存归还
 */
class ProgramServiceTest {

    private ProgramService programService;
    private SeatMapper seatMapper;
    private TicketCategoryMapper ticketCategoryMapper;
    private ProgramMapper programMapper;
    private ProgramShowTimeMapper programShowTimeMapper;
    private ProgramCategoryMapper programCategoryMapper;
    private ProgramEs programEs;
    private BaseDataClient baseDataClient;
    private CompositeContainer compositeContainer;
    private RedisCache redisCache;
    private OrderLockRecordMapper orderLockRecordMapper;

    private static final Long PROGRAM_ID = 10L;
    private static final Long SEAT_ID_1 = 100L;
    private static final Long SEAT_ID_2 = 101L;
    private static final Long TICKET_CATEGORY_ID = 200L;
    private static final Long ORDER_NUMBER = 300L;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                OrderLockRecord.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                Seat.class);
        programMapper = mock(ProgramMapper.class);
        programShowTimeMapper = mock(ProgramShowTimeMapper.class);
        programCategoryMapper = mock(ProgramCategoryMapper.class);
        programEs = mock(ProgramEs.class);
        baseDataClient = mock(BaseDataClient.class);
        compositeContainer = mock(CompositeContainer.class);
        redisCache = mock(RedisCache.class);
        seatMapper = mock(SeatMapper.class);
        ticketCategoryMapper = mock(TicketCategoryMapper.class);
        orderLockRecordMapper = mock(OrderLockRecordMapper.class);
        lenient().when(seatMapper.update(any(), any())).thenReturn(2);
        LocalCacheProgram localCacheProgram = mock(LocalCacheProgram.class);
        LocalCacheProgramGroup localCacheProgramGroup = mock(LocalCacheProgramGroup.class);
        LocalCacheProgramShowTime localCacheProgramShowTime = mock(LocalCacheProgramShowTime.class);
        LocalCacheTicketCategory localCacheTicketCategory = mock(LocalCacheTicketCategory.class);
        ProgramCacheInvalidationService cacheInvalidationService = new ProgramCacheInvalidationService(
                programMapper, ticketCategoryMapper, seatMapper, redisCache,
                mock(RedisStreamPushHandler.class), localCacheProgram, localCacheProgramGroup,
                localCacheProgramShowTime, localCacheTicketCategory);
        ProgramInventoryService inventoryService = new ProgramInventoryService(
                seatMapper, ticketCategoryMapper, orderLockRecordMapper, redisCache);
        programService = new ProgramService(programMapper, mock(ProgramGroupMapper.class), programShowTimeMapper,
                programCategoryMapper, ticketCategoryMapper,
                baseDataClient, mock(UserClient.class),
                mock(OrderClient.class), redisCache, mock(ProgramShowTimeService.class),
                mock(TicketCategoryService.class), mock(ProgramCategoryService.class), programEs,
                mock(ServiceLockTool.class), localCacheProgram, localCacheProgramGroup,
                mock(LocalCacheProgramCategory.class), compositeContainer, cacheInvalidationService,
                inventoryService);
    }

    private Seat seat(Long id, Integer sellStatus) {
        Seat seat = new Seat();
        seat.setId(id);
        seat.setProgramId(PROGRAM_ID);
        seat.setTicketCategoryId(TICKET_CATEGORY_ID);
        seat.setSellStatus(sellStatus);
        return seat;
    }

    private TicketCategoryCountDto countDto(Long ticketCategoryId, Long count) {
        TicketCategoryCountDto dto = new TicketCategoryCountDto();
        dto.setTicketCategoryId(ticketCategoryId);
        dto.setCount(count);
        return dto;
    }

    private ReduceRemainNumberDto reduceDto(Integer sellStatus) {
        ReduceRemainNumberDto dto = new ReduceRemainNumberDto();
        dto.setProgramId(PROGRAM_ID);
        dto.setSeatIdList(List.of(SEAT_ID_1, SEAT_ID_2));
        dto.setSellStatus(sellStatus);
        dto.setTicketCategoryCountDtoList(List.of(countDto(TICKET_CATEGORY_ID, 2L)));
        return dto;
    }

    private ProgramOperateDataDto operateDataDto(Integer sellStatus, Integer orderVersion) {
        ProgramOperateDataDto dto = new ProgramOperateDataDto();
        dto.setProgramId(PROGRAM_ID);
        dto.setSeatIdList(List.of(SEAT_ID_1, SEAT_ID_2));
        dto.setSellStatus(sellStatus);
        dto.setOrderVersion(orderVersion);
        dto.setTicketCategoryCountDtoList(List.of(countDto(TICKET_CATEGORY_ID, 2L)));
        return dto;
    }

    // ==================== operateSeatLockAndTicketCategoryRemainNumber ====================

    @Nested
    class OperateSeatLockAndTicketCategoryRemainNumber {

        @Test
        void 座位不存在_抛异常() {
            when(seatMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());

            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> programService.operateSeatLockAndTicketCategoryRemainNumber(reduceDto(SellStatus.LOCK.getCode())));
            assertEquals(BaseCode.SEAT_NOT_EXIST.getCode(), ex.getCode());
            verify(seatMapper, never()).update(any(Seat.class), any(LambdaUpdateWrapper.class));
        }

        @Test
        void 座位数量与预设不一致_抛异常() {
            when(seatMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(seat(SEAT_ID_1, SellStatus.NO_SOLD.getCode())));

            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> programService.operateSeatLockAndTicketCategoryRemainNumber(reduceDto(SellStatus.LOCK.getCode())));
            assertEquals(BaseCode.SEAT_UPDATE_REL_COUNT_NOT_EQUAL_PRESET_COUNT.getCode(), ex.getCode());
            verify(seatMapper, never()).update(any(Seat.class), any(LambdaUpdateWrapper.class));
        }

        @Test
        void 座位非未售_抛异常() {
            when(seatMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(seat(SEAT_ID_1, SellStatus.NO_SOLD.getCode()), seat(SEAT_ID_2, SellStatus.LOCK.getCode())));

            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> programService.operateSeatLockAndTicketCategoryRemainNumber(reduceDto(SellStatus.LOCK.getCode())));
            assertEquals(BaseCode.SEAT_IS_NOT_NOT_SOLD.getCode(), ex.getCode());
            verify(seatMapper, never()).update(any(Seat.class), any(LambdaUpdateWrapper.class));
        }

        @Test
        void 成功_锁定座位并扣减库存() {
            when(seatMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(seat(SEAT_ID_1, SellStatus.NO_SOLD.getCode()), seat(SEAT_ID_2, SellStatus.NO_SOLD.getCode())));
            when(ticketCategoryMapper.reduceRemainNumber(anyLong(), anyLong(), anyLong())).thenReturn(1);

            Boolean result = programService.operateSeatLockAndTicketCategoryRemainNumber(reduceDto(SellStatus.LOCK.getCode()));

            assertTrue(result);
            verify(seatMapper).update(any(Seat.class), any(LambdaUpdateWrapper.class));
            verify(ticketCategoryMapper).reduceRemainNumber(2L, TICKET_CATEGORY_ID, PROGRAM_ID);
        }

        @Test
        void 库存不足_抛异常() {
            when(seatMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(seat(SEAT_ID_1, SellStatus.NO_SOLD.getCode()), seat(SEAT_ID_2, SellStatus.NO_SOLD.getCode())));
            when(ticketCategoryMapper.reduceRemainNumber(anyLong(), anyLong(), anyLong())).thenReturn(0);

            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> programService.operateSeatLockAndTicketCategoryRemainNumber(reduceDto(SellStatus.LOCK.getCode())));
            assertEquals(BaseCode.UPDATE_TICKET_CATEGORY_COUNT_NOT_CORRECT.getCode(), ex.getCode());
        }
    }

    // ==================== operateProgramData ====================

    @Nested
    class OperateProgramData {

        @Test
        void 座位不存在_抛异常() {
            when(seatMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());

            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> programService.operateProgramData(operateDataDto(SellStatus.SOLD.getCode(), ProgramOrderVersion.V2_VERSION.getValue())));
            assertEquals(BaseCode.SEAT_NOT_EXIST.getCode(), ex.getCode());
        }

        @Test
        void 座位数量与预设不一致_抛异常() {
            when(seatMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(seat(SEAT_ID_1, SellStatus.LOCK.getCode())));

            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> programService.operateProgramData(operateDataDto(SellStatus.SOLD.getCode(), ProgramOrderVersion.V2_VERSION.getValue())));
            assertEquals(BaseCode.SEAT_UPDATE_REL_COUNT_NOT_EQUAL_PRESET_COUNT.getCode(), ex.getCode());
        }

        @Test
        void 操作状态非法_抛异常() {
            when(seatMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(seat(SEAT_ID_1, SellStatus.LOCK.getCode()), seat(SEAT_ID_2, SellStatus.LOCK.getCode())));

            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> programService.operateProgramData(operateDataDto(SellStatus.LOCK.getCode(), ProgramOrderVersion.V2_VERSION.getValue())));
            assertEquals(BaseCode.SEAT_OPERATE_IS_NOT_NOT_SOLD_OR_SOLD.getCode(), ex.getCode());
        }

        @Test
        void V1版本座位已售_抛异常() {
            when(seatMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(seat(SEAT_ID_1, SellStatus.SOLD.getCode()), seat(SEAT_ID_2, SellStatus.NO_SOLD.getCode())));

            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> programService.operateProgramData(operateDataDto(SellStatus.SOLD.getCode(), ProgramOrderVersion.V1_VERSION.getValue())));
            assertEquals(BaseCode.SEAT_SOLD.getCode(), ex.getCode());
        }

        @Test
        void V1版本成功_置已售并扣库存() {
            when(seatMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(seat(SEAT_ID_1, SellStatus.NO_SOLD.getCode()), seat(SEAT_ID_2, SellStatus.NO_SOLD.getCode())));
            when(ticketCategoryMapper.reduceRemainNumber(anyLong(), anyLong(), anyLong())).thenReturn(1);

            Boolean result = programService.operateProgramData(operateDataDto(SellStatus.SOLD.getCode(), ProgramOrderVersion.V1_VERSION.getValue()));

            assertTrue(result);
            verify(seatMapper).update(any(Seat.class), any(LambdaUpdateWrapper.class));
            verify(ticketCategoryMapper).reduceRemainNumber(2L, TICKET_CATEGORY_ID, PROGRAM_ID);
        }

        @Test
        void V1版本取消_置未售并归还库存() {
            when(seatMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(seat(SEAT_ID_1, SellStatus.SOLD.getCode()), seat(SEAT_ID_2, SellStatus.SOLD.getCode())));
            when(ticketCategoryMapper.increaseRemainNumber(anyLong(), anyLong(), anyLong())).thenReturn(1);

            Boolean result = programService.operateProgramData(operateDataDto(SellStatus.NO_SOLD.getCode(), ProgramOrderVersion.V1_VERSION.getValue()));

            assertTrue(result);
            verify(seatMapper).update(any(Seat.class), any(LambdaUpdateWrapper.class));
            verify(ticketCategoryMapper).increaseRemainNumber(2L, TICKET_CATEGORY_ID, PROGRAM_ID);
        }

        @Test
        void V1版本取消_座位已处于未售状态时直接幂等成功且不重复还库存() {
            when(seatMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(seat(SEAT_ID_1, SellStatus.NO_SOLD.getCode()), seat(SEAT_ID_2, SellStatus.NO_SOLD.getCode())));

            Boolean result = programService.operateProgramData(operateDataDto(SellStatus.NO_SOLD.getCode(), ProgramOrderVersion.V1_VERSION.getValue()));

            assertTrue(result);
            verify(seatMapper, never()).update(any(Seat.class), any(LambdaUpdateWrapper.class));
            verify(ticketCategoryMapper, never()).increaseRemainNumber(anyLong(), anyLong(), anyLong());
        }

        @Test
        void V1版本支付_座位已处于已售状态时直接幂等成功且不重复扣库存() {
            when(seatMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(seat(SEAT_ID_1, SellStatus.SOLD.getCode()), seat(SEAT_ID_2, SellStatus.SOLD.getCode())));

            Boolean result = programService.operateProgramData(operateDataDto(SellStatus.SOLD.getCode(), ProgramOrderVersion.V1_VERSION.getValue()));

            assertTrue(result);
            verify(seatMapper, never()).update(any(Seat.class), any(LambdaUpdateWrapper.class));
            verify(ticketCategoryMapper, never()).reduceRemainNumber(anyLong(), anyLong(), anyLong());
        }

        @Test
        void V1版本库存更新失败_抛异常() {
            when(seatMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(seat(SEAT_ID_1, SellStatus.NO_SOLD.getCode()), seat(SEAT_ID_2, SellStatus.NO_SOLD.getCode())));
            when(ticketCategoryMapper.reduceRemainNumber(anyLong(), anyLong(), anyLong())).thenReturn(0);

            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> programService.operateProgramData(operateDataDto(SellStatus.SOLD.getCode(), ProgramOrderVersion.V1_VERSION.getValue())));
            assertEquals(BaseCode.UPDATE_TICKET_CATEGORY_COUNT_NOT_CORRECT.getCode(), ex.getCode());
        }

        @Test
        void V2版本座位非锁定_抛异常() {
            when(seatMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(seat(SEAT_ID_1, SellStatus.LOCK.getCode()), seat(SEAT_ID_2, SellStatus.NO_SOLD.getCode())));

            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> programService.operateProgramData(operateDataDto(SellStatus.SOLD.getCode(), ProgramOrderVersion.V2_VERSION.getValue())));
            assertEquals(BaseCode.SEAT_IS_NOT_NOT_LOCK.getCode(), ex.getCode());
        }

        @Test
        void V2支付成功_锁定转已售不扣库存() {
            when(seatMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(seat(SEAT_ID_1, SellStatus.LOCK.getCode()), seat(SEAT_ID_2, SellStatus.LOCK.getCode())));

            Boolean result = programService.operateProgramData(operateDataDto(SellStatus.SOLD.getCode(), ProgramOrderVersion.V2_VERSION.getValue()));

            assertTrue(result);
            verify(seatMapper).update(any(Seat.class), any(LambdaUpdateWrapper.class));
            // 锁定阶段已扣库存，支付成功不再操作库存
            verify(ticketCategoryMapper, never()).reduceRemainNumber(anyLong(), anyLong(), anyLong());
            verify(ticketCategoryMapper, never()).increaseRemainNumber(anyLong(), anyLong(), anyLong());
        }

        @Test
        void V2支付_座位归属其他订单_抛冲突且不改库() {
            ProgramOperateDataDto dto = operateDataDto(SellStatus.SOLD.getCode(),
                    ProgramOrderVersion.V2_VERSION.getValue());
            dto.setOrderNumber(ORDER_NUMBER);
            Seat otherOwnerSeat = seat(SEAT_ID_1, SellStatus.LOCK.getCode());
            otherOwnerSeat.setLockOrderNumber(ORDER_NUMBER + 1);
            when(seatMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(otherOwnerSeat, seat(SEAT_ID_2, SellStatus.LOCK.getCode())));

            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> programService.operateProgramData(dto));

            assertEquals(BaseCode.ORDER_LOCK_STATE_CONFLICT.getCode(), ex.getCode());
            verify(seatMapper, never()).update(any(Seat.class), any(LambdaUpdateWrapper.class));
        }

        @Test
        void V2支付_本单归属_执行CAS更新() {
            ProgramOperateDataDto dto = operateDataDto(SellStatus.SOLD.getCode(),
                    ProgramOrderVersion.V2_VERSION.getValue());
            dto.setOrderNumber(ORDER_NUMBER);
            Seat ownedSeat = seat(SEAT_ID_1, SellStatus.LOCK.getCode());
            ownedSeat.setLockOrderNumber(ORDER_NUMBER);
            when(seatMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(ownedSeat, seat(SEAT_ID_2, SellStatus.LOCK.getCode())));

            Boolean result = programService.operateProgramData(dto);

            assertTrue(result);
            verify(seatMapper).update(any(Seat.class), any(LambdaUpdateWrapper.class));
        }

        @Test
        void V2取消_锁定转未售并归还库存() {
            when(seatMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(seat(SEAT_ID_1, SellStatus.LOCK.getCode()), seat(SEAT_ID_2, SellStatus.LOCK.getCode())));
            when(ticketCategoryMapper.increaseRemainNumber(anyLong(), anyLong(), anyLong())).thenReturn(1);

            Boolean result = programService.operateProgramData(operateDataDto(SellStatus.NO_SOLD.getCode(), ProgramOrderVersion.V2_VERSION.getValue()));

            assertTrue(result);
            verify(seatMapper).update(any(Seat.class), any(LambdaUpdateWrapper.class));
            verify(ticketCategoryMapper).increaseRemainNumber(2L, TICKET_CATEGORY_ID, PROGRAM_ID);
        }

        @Test
        void V2退款_已售转未售并归还库存() {
            ProgramOperateDataDto dto = operateDataDto(SellStatus.NO_SOLD.getCode(),
                    ProgramOrderVersion.V2_VERSION.getValue());
            dto.setOrderNumber(ORDER_NUMBER);
            when(seatMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(seat(SEAT_ID_1, SellStatus.SOLD.getCode()),
                            seat(SEAT_ID_2, SellStatus.SOLD.getCode())));
            OrderLockRecord lockRecord = new OrderLockRecord();
            lockRecord.setId(1L);
            lockRecord.setProgramId(PROGRAM_ID);
            lockRecord.setOrderNumber(ORDER_NUMBER);
            lockRecord.setLockStatus(OrderLockStatus.SOLD.getCode());
            when(orderLockRecordMapper.selectOne(any())).thenReturn(lockRecord);
            when(ticketCategoryMapper.increaseRemainNumber(anyLong(), anyLong(), anyLong())).thenReturn(1);

            Boolean result = programService.operateProgramData(dto);

            assertTrue(result);
            verify(seatMapper).update(any(Seat.class), any(LambdaUpdateWrapper.class));
            verify(ticketCategoryMapper).increaseRemainNumber(2L, TICKET_CATEGORY_ID, PROGRAM_ID);
            verify(orderLockRecordMapper).update(any(), any());
        }

        @Test
        void V2显式退款_无锁座记录也可回迁并归还库存() {
            ProgramOperateDataDto dto = operateDataDto(SellStatus.NO_SOLD.getCode(),
                    ProgramOrderVersion.V2_VERSION.getValue());
            dto.setOrderNumber(ORDER_NUMBER);
            dto.setOperateStatus(com.ticketflow.enums.OrderStatus.REFUND.getCode());
            when(seatMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(seat(SEAT_ID_1, SellStatus.SOLD.getCode()),
                            seat(SEAT_ID_2, SellStatus.SOLD.getCode())));
            when(orderLockRecordMapper.selectOne(any())).thenReturn(null);
            when(ticketCategoryMapper.increaseRemainNumber(anyLong(), anyLong(), anyLong())).thenReturn(1);

            Boolean result = programService.operateProgramData(dto);

            assertTrue(result);
            verify(seatMapper).update(any(Seat.class), any(LambdaUpdateWrapper.class));
            verify(ticketCategoryMapper).increaseRemainNumber(2L, TICKET_CATEGORY_ID, PROGRAM_ID);
        }

        @Test
        void V2取消库存归还失败_抛异常() {
            when(seatMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(seat(SEAT_ID_1, SellStatus.LOCK.getCode()), seat(SEAT_ID_2, SellStatus.LOCK.getCode())));
            when(ticketCategoryMapper.increaseRemainNumber(anyLong(), anyLong(), anyLong())).thenReturn(0);

            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> programService.operateProgramData(operateDataDto(SellStatus.NO_SOLD.getCode(), ProgramOrderVersion.V2_VERSION.getValue())));
            assertEquals(BaseCode.UPDATE_TICKET_CATEGORY_COUNT_NOT_CORRECT.getCode(), ex.getCode());
        }

        @Test
        void V2支付_座位已处于已售状态时直接幂等成功() {
            when(seatMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(seat(SEAT_ID_1, SellStatus.SOLD.getCode()), seat(SEAT_ID_2, SellStatus.SOLD.getCode())));

            Boolean result = programService.operateProgramData(operateDataDto(SellStatus.SOLD.getCode(), ProgramOrderVersion.V2_VERSION.getValue()));

            assertTrue(result);
            verify(seatMapper, never()).update(any(Seat.class), any(LambdaUpdateWrapper.class));
            verify(ticketCategoryMapper, never()).reduceRemainNumber(anyLong(), anyLong(), anyLong());
            verify(ticketCategoryMapper, never()).increaseRemainNumber(anyLong(), anyLong(), anyLong());
        }

        @Test
        void V2取消_座位已处于未售状态时直接幂等成功且不重复还库存() {
            when(seatMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(seat(SEAT_ID_1, SellStatus.NO_SOLD.getCode()), seat(SEAT_ID_2, SellStatus.NO_SOLD.getCode())));

            Boolean result = programService.operateProgramData(operateDataDto(SellStatus.NO_SOLD.getCode(), ProgramOrderVersion.V2_VERSION.getValue()));

            assertTrue(result);
            verify(seatMapper, never()).update(any(Seat.class), any(LambdaUpdateWrapper.class));
            verify(ticketCategoryMapper, never()).increaseRemainNumber(anyLong(), anyLong(), anyLong());
        }

        @Test
        void 订单版本为空_不抛NPE_按非V2处理() {
            when(seatMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(seat(SEAT_ID_1, SellStatus.NO_SOLD.getCode()), seat(SEAT_ID_2, SellStatus.NO_SOLD.getCode())));
            when(ticketCategoryMapper.reduceRemainNumber(anyLong(), anyLong(), anyLong())).thenReturn(1);

            Boolean result = programService.operateProgramData(operateDataDto(SellStatus.SOLD.getCode(), null));

            // orderVersion=null 不应 NPE，按 V1（非 V2）语义处理
            assertTrue(result);
            verify(ticketCategoryMapper).reduceRemainNumber(2L, TICKET_CATEGORY_ID, PROGRAM_ID);
        }
    }

    @Nested
    class ProgramQueryLayer {

        private ProgramMapper programMapper;
        private ProgramShowTimeMapper programShowTimeMapper;
        private ProgramCategoryMapper programCategoryMapper;
        private ProgramEs programEs;
        private BaseDataClient baseDataClient;
        private CompositeContainer compositeContainer;

        @BeforeEach
        void setUp() {
            // @Nested 里的字段会遮蔽外层同名字段，而 programService 是外层 setUp 用外层 mock 构造的；
            // 这里必须把外层实例重新指到本类的 mock 上，否则被测对象拿到的是上一个测试的 mock。
            programMapper = ProgramServiceTest.this.programMapper;
            programShowTimeMapper = ProgramServiceTest.this.programShowTimeMapper;
            programCategoryMapper = ProgramServiceTest.this.programCategoryMapper;
            programEs = ProgramServiceTest.this.programEs;
            baseDataClient = ProgramServiceTest.this.baseDataClient;
            compositeContainer = ProgramServiceTest.this.compositeContainer;
        }

        private ProgramPageListDto pageListDto(Integer timeType) {
            ProgramPageListDto dto = new ProgramPageListDto();
            dto.setTimeType(timeType);
            dto.setPageNumber(1);
            dto.setPageSize(10);
            return dto;
        }

        @Test
        void setQueryTime_今日_起止为当天() {
            ProgramPageListDto dto = pageListDto(ProgramTimeType.TODAY);
            programService.setQueryTime(dto);
            assertEquals(dto.getStartDateTime(), dto.getEndDateTime());
            assertEquals(DateUtils.now(FORMAT_DATE), dto.getStartDateTime());
        }

        @Test
        void setQueryTime_明日_结束为明天() {
            ProgramPageListDto dto = pageListDto(ProgramTimeType.TOMORROW);
            programService.setQueryTime(dto);
            assertEquals(DateUtils.addDay(dto.getStartDateTime(), 1), dto.getEndDateTime());
        }

        @Test
        void setQueryTime_本周_结束为下周() {
            ProgramPageListDto dto = pageListDto(ProgramTimeType.WEEK);
            programService.setQueryTime(dto);
            assertEquals(DateUtils.addWeek(dto.getStartDateTime(), 1), dto.getEndDateTime());
        }

        @Test
        void setQueryTime_本月_结束为下月() {
            ProgramPageListDto dto = pageListDto(ProgramTimeType.MONTH);
            programService.setQueryTime(dto);
            assertEquals(DateUtils.addMonth(dto.getStartDateTime(), 1), dto.getEndDateTime());
        }

        @Test
        void setQueryTime_日历缺开始时间_抛异常() {
            ProgramPageListDto dto = pageListDto(ProgramTimeType.CALENDAR);
            dto.setEndDateTime(DateUtils.now(FORMAT_DATE));
            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> programService.setQueryTime(dto));
            assertEquals(BaseCode.START_DATE_TIME_NOT_EXIST.getCode(), ex.getCode());
        }

        @Test
        void setQueryTime_日历缺结束时间_抛异常() {
            ProgramPageListDto dto = pageListDto(ProgramTimeType.CALENDAR);
            dto.setStartDateTime(DateUtils.now(FORMAT_DATE));
            TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                    () -> programService.setQueryTime(dto));
            assertEquals(BaseCode.END_DATE_TIME_NOT_EXIST.getCode(), ex.getCode());
        }

        @Test
        void setQueryTime_日历时间齐全_不抛并保留() {
            ProgramPageListDto dto = pageListDto(ProgramTimeType.CALENDAR);
            Date start = DateUtils.now(FORMAT_DATE);
            Date end = DateUtils.addDay(start, 1);
            dto.setStartDateTime(start);
            dto.setEndDateTime(end);
            programService.setQueryTime(dto);
            assertEquals(start, dto.getStartDateTime());
            assertEquals(end, dto.getEndDateTime());
        }

        @Test
        void setQueryTime_非法类型_清空时间() {
            ProgramPageListDto dto = pageListDto(999);
            dto.setStartDateTime(DateUtils.now(FORMAT_DATE));
            dto.setEndDateTime(DateUtils.now(FORMAT_DATE));
            programService.setQueryTime(dto);
            assertTrue(dto.getStartDateTime() == null && dto.getEndDateTime() == null);
        }

        @Test
        void selectHomeList_ES有数据_直接返回不查DB() {
            ProgramHomeVo homeVo = new ProgramHomeVo();
            when(programEs.selectHomeList(any())).thenReturn(List.of(homeVo));

            List<ProgramHomeVo> result = programService.selectHomeList(new ProgramListDto());

            assertEquals(1, result.size());
            verify(programMapper, never()).selectHomeList(any());
        }

        @Test
        void selectHomeList_ES空且DB无数据_返回空() {
            when(programEs.selectHomeList(any())).thenReturn(null);
            when(programMapper.selectHomeList(any())).thenReturn(List.of());

            List<ProgramHomeVo> result = programService.selectHomeList(new ProgramListDto());

            assertTrue(result.isEmpty());
        }

        @Test
        void selectHomeList_ES空_走DB兜底组装() {
            Program program = new Program();
            program.setId(PROGRAM_ID);
            program.setParentProgramCategoryId(1L);
            when(programEs.selectHomeList(any())).thenReturn(null);
            when(programMapper.selectHomeList(any())).thenReturn(List.of(program));
            ProgramShowTime showTime = new ProgramShowTime();
            showTime.setProgramId(PROGRAM_ID);
            Date showDate = DateUtils.now(FORMAT_DATE);
            showTime.setShowTime(showDate);
            when(programShowTimeMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(showTime));
            ProgramCategory category = new ProgramCategory();
            category.setId(1L);
            category.setName("演唱会");
            when(programCategoryMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(category));
            TicketCategoryAggregate aggregate = new TicketCategoryAggregate();
            aggregate.setProgramId(PROGRAM_ID);
            aggregate.setMinPrice(new BigDecimal("100"));
            aggregate.setMaxPrice(new BigDecimal("500"));
            when(ticketCategoryMapper.selectAggregateList(anyList())).thenReturn(List.of(aggregate));

            List<ProgramHomeVo> result = programService.selectHomeList(new ProgramListDto());

            assertEquals(1, result.size());
            ProgramHomeVo homeVo = result.get(0);
            assertEquals("演唱会", homeVo.getCategoryName());
            assertEquals(1L, homeVo.getCategoryId());
            ProgramListVo listVo = homeVo.getProgramListVoList().get(0);
            assertEquals(showDate, listVo.getShowTime());
            assertEquals(new BigDecimal("100"), listVo.getMinPrice());
            assertEquals(new BigDecimal("500"), listVo.getMaxPrice());
        }

        @Test
        void selectPage_ES有数据_直接返回() {
            PageVo<ProgramListVo> pageVo = new PageVo<>(1L, 10L, 1L, List.of(new ProgramListVo()));
            when(programEs.selectPage(any())).thenReturn(pageVo);

            PageVo<ProgramListVo> result = programService.selectPage(pageListDto(ProgramTimeType.ALL));

            assertEquals(1, result.getList().size());
            verify(programMapper, never()).selectPage(any(IPage.class), any(ProgramPageListDto.class));
        }

        @Test
        void selectPage_ES空_走DB分页组装() {
            when(programEs.selectPage(any())).thenReturn(null);
            ProgramJoinShowTime joinShowTime = new ProgramJoinShowTime();
            joinShowTime.setId(PROGRAM_ID);
            joinShowTime.setProgramCategoryId(1L);
            joinShowTime.setAreaId(2L);
            IPage<ProgramJoinShowTime> iPage = mock(IPage.class);
            when(iPage.getRecords()).thenReturn(List.of(joinShowTime));
            when(iPage.getCurrent()).thenReturn(1L);
            when(iPage.getSize()).thenReturn(10L);
            when(iPage.getTotal()).thenReturn(1L);
            when(programMapper.selectPage(any(IPage.class), any(ProgramPageListDto.class))).thenReturn(iPage);
            ProgramCategory category = new ProgramCategory();
            category.setId(1L);
            category.setName("演唱会");
            when(programCategoryMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(category));
            TicketCategoryAggregate aggregate = new TicketCategoryAggregate();
            aggregate.setProgramId(PROGRAM_ID);
            aggregate.setMinPrice(new BigDecimal("100"));
            aggregate.setMaxPrice(new BigDecimal("500"));
            when(ticketCategoryMapper.selectAggregateList(anyList())).thenReturn(List.of(aggregate));
            ApiResponse<List<AreaVo>> areaResponse = mock(ApiResponse.class);
            when(areaResponse.getCode()).thenReturn(ApiResponse.ok().getCode());
            AreaVo areaVo = new AreaVo();
            areaVo.setId(2L);
            areaVo.setName("北京");
            when(areaResponse.getData()).thenReturn(List.of(areaVo));
            when(baseDataClient.selectByIdList(any())).thenReturn(areaResponse);

            PageVo<ProgramListVo> result = programService.selectPage(pageListDto(ProgramTimeType.ALL));

            assertEquals(1L, result.getTotalSize());
            ProgramListVo listVo = result.getList().get(0);
            assertEquals("北京", listVo.getAreaName());
            assertEquals("演唱会", listVo.getProgramCategoryName());
            assertEquals(new BigDecimal("100"), listVo.getMinPrice());
            assertEquals(new BigDecimal("500"), listVo.getMaxPrice());
            verify(baseDataClient).selectByIdList(any());
        }

        @Test
        void recommendList_ES有数据_直接返回并执行校验() {
            when(programEs.recommendList(any())).thenReturn(List.of(new ProgramListVo()));

            List<ProgramListVo> result = programService.recommendList(new ProgramRecommendListDto());

            assertEquals(1, result.size());
            verify(compositeContainer).execute(any(), any());
            verify(programMapper, never()).selectPage(any(IPage.class), any(ProgramPageListDto.class));
        }

        @Test
        void recommendList_ES空_走DB兜底按热度取10条() {
            when(programEs.recommendList(any())).thenReturn(null);
            IPage<ProgramJoinShowTime> iPage = mock(IPage.class);
            when(iPage.getRecords()).thenReturn(List.of());
            when(programMapper.selectPage(any(IPage.class), any(ProgramPageListDto.class))).thenReturn(iPage);

            List<ProgramListVo> result = programService.recommendList(new ProgramRecommendListDto());

            assertTrue(result.isEmpty());
            verify(programMapper).selectPage(any(IPage.class), argThat((ProgramPageListDto dto) ->
                    dto.getType() != null && dto.getType() == 2
                            && dto.getPageNumber() != null && dto.getPageNumber() == 1
                            && dto.getPageSize() != null && dto.getPageSize() == 10));
        }

        @Test
        void getById_Redis命中_直接返回() {
            // 必须用外层 setUp 注入给 programService 的那个 redisCache，局部新建的 mock 不在被测对象里
            RedisCache redisCache = ProgramServiceTest.this.redisCache;

            ProgramVo mockVo = new ProgramVo();
            mockVo.setId(1001L);
            mockVo.setTitle("Redis演出");
            when(redisCache.get(any(), eq(ProgramVo.class))).thenReturn(mockVo);

            ProgramVo result = programService.getById(1001L, 300L, TimeUnit.SECONDS);

            assertEquals(1001L, result.getId());
            assertEquals("Redis演出", result.getTitle());
            verify(redisCache).get(any(), eq(ProgramVo.class));
        }
    }
}
