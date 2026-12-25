package com.ticketflow.program.service;

import com.ticketflow.program.service.inventory.ProgramInventoryBatchProjector;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ticketflow.contract.domain.ProgramInventoryProjectionEvent;
import com.ticketflow.contract.dto.TicketCategoryCountDto;
import com.ticketflow.program.entity.OrderLockRecord;
import com.ticketflow.program.entity.Seat;
import com.ticketflow.program.mapper.OrderLockRecordMapper;
import com.ticketflow.program.mapper.SeatMapper;
import com.ticketflow.program.mapper.TicketCategoryMapper;
import com.ticketflow.program.service.enums.OrderLockStatus;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 库存微批投影乱序/重投/聚合单测。
 */
class ProgramInventoryBatchProjectorTest {

    private SeatMapper seatMapper;
    private TicketCategoryMapper ticketCategoryMapper;
    private OrderLockRecordMapper orderLockRecordMapper;
    private ProgramInventoryBatchProjector projector;

    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                OrderLockRecord.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                Seat.class);
    }

    @BeforeEach
    void setUp() {
        seatMapper = mock(SeatMapper.class);
        ticketCategoryMapper = mock(TicketCategoryMapper.class);
        orderLockRecordMapper = mock(OrderLockRecordMapper.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        projector = new ProgramInventoryBatchProjector(seatMapper, ticketCategoryMapper,
                orderLockRecordMapper, new TransactionTemplate(txManager));
    }

    private ProgramInventoryProjectionEvent event(long orderNumber, int targetStatus, int operateStatus,
                                                  List<Long> seatIds, long categoryId, long count) {
        ProgramInventoryProjectionEvent event = new ProgramInventoryProjectionEvent();
        event.setOrderNumber(orderNumber);
        event.setProgramId(10L);
        event.setTargetLockStatus(targetStatus);
        event.setOperateOrderStatus(operateStatus);
        event.setSeatIds(seatIds);
        event.setCategoryCounts(List.of(new TicketCategoryCountDto(categoryId, count)));
        event.setEventTimeMs(System.currentTimeMillis());
        return event;
    }

    private OrderLockRecord lockRecord(long orderNumber, OrderLockStatus status) {
        OrderLockRecord record = new OrderLockRecord();
        record.setId(1L);
        record.setOrderNumber(orderNumber);
        record.setProgramId(10L);
        record.setLockStatus(status.getCode());
        return record;
    }

    @Test
    void CANCEL先到LOCK后到_墓碑生效且座位余票不被扣() {
        // 第一条取消事件查不到锁座记录；第二条迟到的 LOCK 查到墓碑后幂等跳过
        when(orderLockRecordMapper.selectList(any())).thenReturn(List.of());
        List<ProgramInventoryProjectionEvent> events = List.of(
                event(100L, ProgramInventoryProjectionEvent.LOCK_STATUS_RELEASED,
                        ProgramInventoryProjectionEvent.OPERATE_CANCEL, List.of(1L), 60L, 1L),
                event(100L, ProgramInventoryProjectionEvent.LOCK_STATUS_LOCKED,
                        ProgramInventoryProjectionEvent.OPERATE_CREATE, List.of(1L), 60L, 1L));

        projector.projectBatch(events);

        ArgumentCaptor<OrderLockRecord> captor = ArgumentCaptor.forClass(OrderLockRecord.class);
        verify(orderLockRecordMapper, times(1)).insert(captor.capture());
        assertEquals(OrderLockStatus.RELEASED.getCode(), captor.getValue().getLockStatus());
        verify(seatMapper, never()).update(any(), any());
        verify(ticketCategoryMapper, never()).applyRemainDelta(anyLong(), anyLong(), anyLong(), anyLong());
    }

    @Test
    void LOCK重投两次只扣一次余票() {
        when(orderLockRecordMapper.selectList(any())).thenReturn(List.of());
        when(seatMapper.update(any(), any())).thenReturn(1);
        when(ticketCategoryMapper.applyRemainDelta(10L, 60L, -1L, 1L)).thenReturn(1);
        List<ProgramInventoryProjectionEvent> events = List.of(
                event(100L, ProgramInventoryProjectionEvent.LOCK_STATUS_LOCKED,
                        ProgramInventoryProjectionEvent.OPERATE_CREATE, List.of(1L), 60L, 1L),
                event(100L, ProgramInventoryProjectionEvent.LOCK_STATUS_LOCKED,
                        ProgramInventoryProjectionEvent.OPERATE_CREATE, List.of(1L), 60L, 1L));

        projector.projectBatch(events);

        verify(orderLockRecordMapper, times(1)).insert(any(OrderLockRecord.class));
        verify(seatMapper, times(1)).update(any(), any());
        verify(ticketCategoryMapper, times(1)).applyRemainDelta(10L, 60L, -1L, 1L);
    }

    @Test
    void 批内100单同票档合并为1次票档更新() {
        List<ProgramInventoryProjectionEvent> events = new ArrayList<>();
        for (long i = 1; i <= 100; i++) {
            events.add(event(1000L + i, ProgramInventoryProjectionEvent.LOCK_STATUS_LOCKED,
                    ProgramInventoryProjectionEvent.OPERATE_CREATE, List.of(i), 60L, 1L));
        }
        when(orderLockRecordMapper.selectList(any())).thenReturn(List.of());
        when(seatMapper.update(any(), any())).thenReturn(1);
        when(ticketCategoryMapper.applyRemainDelta(10L, 60L, -100L, 100L)).thenReturn(1);

        projector.projectBatch(events);

        verify(orderLockRecordMapper, times(100)).insert(any(OrderLockRecord.class));
        verify(ticketCategoryMapper, times(1)).applyRemainDelta(10L, 60L, -100L, 100L);
    }

    @Test
    void 旧单CANCEL迟到时座位已被新单占用_CAS保护新单且不回补余票() {
        when(orderLockRecordMapper.selectList(any()))
                .thenReturn(List.of(lockRecord(100L, OrderLockStatus.LOCKED)));
        // 座位已属于新订单：按旧订单号+owner 查询不到可释放座位
        when(seatMapper.selectList(any())).thenReturn(List.of());

        projector.projectBatch(List.of(event(100L, ProgramInventoryProjectionEvent.LOCK_STATUS_RELEASED,
                ProgramInventoryProjectionEvent.OPERATE_CANCEL, List.of(1L), 60L, 1L)));

        verify(seatMapper, never()).update(any(), any());
        verify(ticketCategoryMapper, never()).applyRemainDelta(anyLong(), anyLong(), anyLong(), anyLong());
        verify(orderLockRecordMapper, times(1)).update(eq(null), any());
    }

    @Test
    void LOCK后CANCEL正常释放并回补余票() {
        when(orderLockRecordMapper.selectList(any()))
                .thenReturn(List.of(lockRecord(100L, OrderLockStatus.LOCKED)));
        Seat seat = new Seat();
        seat.setId(1L);
        seat.setProgramId(10L);
        seat.setTicketCategoryId(60L);
        seat.setSellStatus(2);
        seat.setLockOrderNumber(100L);
        when(seatMapper.selectList(any())).thenReturn(List.of(seat));
        when(ticketCategoryMapper.applyRemainDelta(10L, 60L, 1L, 0L)).thenReturn(1);

        projector.projectBatch(List.of(event(100L, ProgramInventoryProjectionEvent.LOCK_STATUS_RELEASED,
                ProgramInventoryProjectionEvent.OPERATE_CANCEL, List.of(1L), 60L, 1L)));

        verify(seatMapper, times(1)).update(eq(null), any());
        verify(ticketCategoryMapper, times(1)).applyRemainDelta(10L, 60L, 1L, 0L);
        verify(orderLockRecordMapper, times(1)).update(eq(null), any());
    }
}
