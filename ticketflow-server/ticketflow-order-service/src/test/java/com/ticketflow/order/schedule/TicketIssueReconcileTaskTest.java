package com.ticketflow.order.schedule;

import com.ticketflow.order.entity.Order;
import com.ticketflow.order.entity.OrderTicketUser;
import com.ticketflow.order.entity.Ticket;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.order.mapper.OrderTicketUserMapper;
import com.ticketflow.redisson.lock.LockType;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.order.service.ticket.TicketService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 出票补发任务测试：成功出票记指标、单笔失败不中断整轮、未抢到锁跳过本轮。
 */
class TicketIssueReconcileTaskTest {

    private OrderMapper orderMapper;
    private OrderTicketUserMapper orderTicketUserMapper;
    private com.ticketflow.order.mapper.TicketMapper ticketMapper;
    private TicketService ticketService;
    private ServiceLockTool serviceLockTool;
    private RLock lock;
    private SimpleMeterRegistry meterRegistry;
    private TicketIssueReconcileTask task;

    @BeforeEach
    void setUp() {
        orderMapper = mock(OrderMapper.class);
        orderTicketUserMapper = mock(OrderTicketUserMapper.class);
        ticketService = mock(TicketService.class);
        serviceLockTool = mock(ServiceLockTool.class);
        lock = mock(RLock.class);
        meterRegistry = new SimpleMeterRegistry();
        ticketMapper = mock(com.ticketflow.order.mapper.TicketMapper.class);
        task = new TicketIssueReconcileTask(
                orderMapper, orderTicketUserMapper, ticketMapper, ticketService, serviceLockTool, meterRegistry);
        ReflectionTestUtils.setField(task, "enabled", true);
        ReflectionTestUtils.setField(task, "batchSize", 10);
        ReflectionTestUtils.setField(task, "lookbackDays", 2);
        when(serviceLockTool.getLock(any(LockType.class), anyString(), any(String[].class)))
                .thenReturn(lock);
        when(serviceLockTool.tryLock(eq(lock), anyString())).thenReturn(true);
        when(lock.isHeldByCurrentThread()).thenReturn(true);
    }

    @Test
    void emptyRoundRecordsMetricAndReleasesLock() {
        when(orderMapper.selectRecentPaidOrders(any(), anyInt())).thenReturn(List.of());

        task.reconcile();

        verify(lock).unlock();
        verify(ticketService, never()).issueForPaidOrder(any(), any());
        org.junit.jupiter.api.Assertions.assertEquals(1.0,
                meterRegistry.get("ticketflow_ticket_operate_total")
                        .tag("result", "issue_empty").counter().count());
    }

    @Test
    void successIssuesTicketsAndRecordsMetric() {
        Order order = new Order();
        order.setOrderNumber(1001L);
        OrderTicketUser ticketUser = new OrderTicketUser();
        ticketUser.setOrderNumber(1001L);
        ticketUser.setSeatId(2001L);
        Ticket ticket = new Ticket();
        when(orderMapper.selectRecentPaidOrders(any(), anyInt())).thenReturn(List.of(order));
        when(orderTicketUserMapper.selectList(any())).thenReturn(List.of(ticketUser));
        when(ticketService.issueForPaidOrder(order, List.of(ticketUser))).thenReturn(List.of(ticket));

        task.reconcile();

        verify(ticketService).issueForPaidOrder(order, List.of(ticketUser));
        org.junit.jupiter.api.Assertions.assertEquals(1.0,
                meterRegistry.get("ticketflow_ticket_operate_total")
                        .tag("result", "issue_reconciled").counter().count());
    }

    @Test
    void singleOrderFailureDoesNotAbortRound() {
        Order failed = new Order();
        failed.setOrderNumber(1001L);
        Order ok = new Order();
        ok.setOrderNumber(1002L);
        OrderTicketUser ticketUser = new OrderTicketUser();
        when(orderMapper.selectRecentPaidOrders(any(), anyInt())).thenReturn(List.of(failed, ok));
        when(orderTicketUserMapper.selectList(any())).thenReturn(List.of(ticketUser));
        when(ticketService.issueForPaidOrder(eq(failed), any())).thenThrow(new RuntimeException("db down"));
        when(ticketService.issueForPaidOrder(eq(ok), any())).thenReturn(List.of());

        task.reconcile();

        verify(ticketService).issueForPaidOrder(eq(failed), any());
        verify(ticketService).issueForPaidOrder(eq(ok), any());
        org.junit.jupiter.api.Assertions.assertEquals(1.0,
                meterRegistry.get("ticketflow_ticket_operate_total")
                        .tag("result", "issue_fail").counter().count());
    }

    @Test
    void lockNotAcquiredSkipsRound() {
        when(serviceLockTool.tryLock(eq(lock), anyString())).thenReturn(false);

        task.reconcile();

        verify(ticketService, never()).issueForPaidOrder(any(), any());
        verify(lock, never()).unlock();
    }
}