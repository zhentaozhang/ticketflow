package com.ticketflow.order.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ticketflow.api.ApiResponse;
import com.ticketflow.contract.client.PayClient;
import com.ticketflow.contract.client.ProgramClient;
import com.ticketflow.contract.client.UserClient;
import com.ticketflow.contract.domain.WaitlistMatchResult;
import com.ticketflow.contract.dto.TicketCategoryListDto;
import com.ticketflow.contract.dto.TicketUserListDto;
import com.ticketflow.contract.vo.TicketCategoryDetailVo;
import com.ticketflow.contract.vo.TicketUserVo;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.idgenerator.UidGenerator;
import com.ticketflow.order.dto.WaitlistCancelDto;
import com.ticketflow.order.dto.WaitlistCreateDto;
import com.ticketflow.order.entity.Order;
import com.ticketflow.order.entity.WaitlistOrder;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.order.mapper.OrderTicketUserMapper;
import com.ticketflow.order.mapper.ProgramSyncMapper;
import com.ticketflow.order.mapper.WaitlistOrderMapper;
import com.ticketflow.order.service.ticket.TicketService;
import com.ticketflow.order.service.waitlist.WaitlistService;
import com.ticketflow.redis.RedisCache;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 候补服务单测：创建校验（票档价格/购票人归属/数量上限）、取消 CAS、兑现结果分类与 outbox 登记。
 */
class WaitlistServiceTest {

    private WaitlistOrderMapper waitlistOrderMapper;
    private UidGenerator uidGenerator;
    private RedisCache redisCache;
    private OrderMapper orderMapper;
    private OrderTicketUserMapper orderTicketUserMapper;
    private TicketService ticketService;
    private PayClient payClient;
    private ProgramClient programClient;
    private UserClient userClient;
    private ProgramSyncMapper programSyncMapper;
    private WaitlistService service;

    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), WaitlistOrder.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Order.class);
    }

    @BeforeEach
    void setUp() {
        waitlistOrderMapper = mock(WaitlistOrderMapper.class);
        uidGenerator = mock(UidGenerator.class);
        redisCache = mock(RedisCache.class);
        orderMapper = mock(OrderMapper.class);
        orderTicketUserMapper = mock(OrderTicketUserMapper.class);
        ticketService = mock(TicketService.class);
        payClient = mock(PayClient.class);
        programClient = mock(ProgramClient.class);
        userClient = mock(UserClient.class);
        programSyncMapper = mock(ProgramSyncMapper.class);
        service = new WaitlistService(waitlistOrderMapper, uidGenerator, redisCache, orderMapper,
                orderTicketUserMapper, ticketService, payClient, programClient, userClient, programSyncMapper);
        when(uidGenerator.getUid()).thenReturn(1L);
        when(uidGenerator.getOrderNumber(anyLong())).thenReturn(1001L, 9001L);
        when(programSyncMapper.enqueue(anyLong(), any(), anyString())).thenReturn(1);
    }

    private WaitlistCreateDto createDto(int count, List<Long> ticketUserIds, BigDecimal totalAmount) {
        WaitlistCreateDto dto = new WaitlistCreateDto();
        dto.setProgramId(10L);
        dto.setTicketCategoryId(20L);
        dto.setTicketCount(count);
        dto.setTicketUserIds(ticketUserIds);
        dto.setTotalAmount(totalAmount);
        return dto;
    }

    private void mockPrice(BigDecimal price) {
        TicketCategoryDetailVo vo = new TicketCategoryDetailVo();
        vo.setId(20L);
        vo.setPrice(price);
        when(programClient.selectList(any(TicketCategoryListDto.class)))
                .thenReturn(ApiResponse.ok(List.of(vo)));
    }

    private void mockTicketUsers(Long... ids) {
        List<TicketUserVo> users = new java.util.ArrayList<>();
        for (Long id : ids) {
            TicketUserVo vo = new TicketUserVo();
            vo.setId(id);
            users.add(vo);
        }
        when(userClient.list(any(TicketUserListDto.class))).thenReturn(ApiResponse.ok(users));
    }

    @Test
    void createShouldRejectClientPriceMismatch() {
        mockPrice(new BigDecimal("199"));
        WaitlistCreateDto dto = createDto(2, null, new BigDecimal("1"));

        TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                () -> service.create(1L, dto));
        assertEquals(BaseCode.PRICE_ERROR.getCode(), ex.getCode());
        verify(waitlistOrderMapper, never()).insert(any(WaitlistOrder.class));
    }

    @Test
    void createShouldRejectTicketUserNotOwned() {
        mockPrice(new BigDecimal("199"));
        mockTicketUsers(7L);
        WaitlistCreateDto dto = createDto(1, List.of(8L), new BigDecimal("199"));

        TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                () -> service.create(1L, dto));
        assertEquals(BaseCode.TICKET_USER_EMPTY.getCode(), ex.getCode());
    }

    @Test
    void createShouldRejectTicketCountOverLimit() {
        WaitlistCreateDto dto = createDto(11, null, null);

        TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                () -> service.create(1L, dto));
        assertEquals(BaseCode.ARGUMENT_EMPTY.getCode(), ex.getCode());
    }

    @Test
    void createShouldUseServerComputedAmountAndEnqueue() {
        mockPrice(new BigDecimal("199"));
        mockTicketUsers(7L, 8L);
        WaitlistCreateDto dto = createDto(2, List.of(7L, 8L), new BigDecimal("398"));

        Long waitlistNo = service.create(1L, dto);

        assertEquals(1001L, waitlistNo);
        verify(waitlistOrderMapper).insert(any(WaitlistOrder.class));
        verify(redisCache).executeScript(any(), anyList(), any(), any());
    }

    @Test
    void cancelShouldReturnFalseWhenCasMissed() {
        WaitlistOrder order = new WaitlistOrder();
        order.setWaitlistNo(1001L);
        order.setUserId(1L);
        order.setWaitlistStatus(1);
        order.setProgramId(10L);
        order.setTicketCategoryId(20L);
        when(waitlistOrderMapper.selectOne(any())).thenReturn(order);
        when(waitlistOrderMapper.update(any(), any())).thenReturn(0);

        WaitlistCancelDto dto = new WaitlistCancelDto();
        dto.setWaitlistNo(1001L);

        assertFalse(service.cancel(1L, dto));
        verify(redisCache, never()).executeScript(any(), anyList(), any(), any());
    }

    @Test
    void markFulfilledShouldReportCancelledWaitlistAsUnfulfilled() {
        WaitlistOrder waitlist = new WaitlistOrder();
        waitlist.setWaitlistNo(1001L);
        waitlist.setWaitlistStatus(4);
        when(waitlistOrderMapper.selectOne(any())).thenReturn(waitlist);

        WaitlistMatchResult match = new WaitlistMatchResult();
        match.setWaitlistNo(1001L);
        match.setOrderNumber(9001L);
        match.setSeatIds(List.of(1L));

        WaitlistService.FulfillOutcome outcome = service.markFulfilled(List.of(match), 10L, 20L);

        assertTrue(outcome.fulfilled().isEmpty());
        assertEquals(1, outcome.unfulfilled().size());
        verify(orderMapper, never()).insert(any(Order.class));
    }

    @Test
    void markFulfilledShouldCreatePaidOrderAndEnqueueOutbox() {
        WaitlistOrder waitlist = new WaitlistOrder();
        waitlist.setWaitlistNo(1001L);
        waitlist.setUserId(1L);
        waitlist.setProgramId(10L);
        waitlist.setTicketCategoryId(20L);
        waitlist.setTicketCount(1);
        waitlist.setTicketUserIds("[7]");
        waitlist.setTotalAmount(new BigDecimal("199"));
        waitlist.setWaitlistStatus(1);
        when(waitlistOrderMapper.selectOne(any())).thenReturn(waitlist);
        when(waitlistOrderMapper.update(any(), any())).thenReturn(1);
        when(orderMapper.selectOne(any())).thenReturn(null);

        WaitlistMatchResult match = new WaitlistMatchResult();
        match.setWaitlistNo(1001L);
        match.setOrderNumber(9001L);
        match.setSeatIds(List.of(5L));

        WaitlistService.FulfillOutcome outcome = service.markFulfilled(List.of(match), 10L, 20L);

        assertEquals(1, outcome.fulfilled().size());
        assertTrue(outcome.unfulfilled().isEmpty());
        assertEquals(9001L, outcome.fulfilled().get(0).orderNumber());
        verify(orderMapper).insert(any(Order.class));
        verify(programSyncMapper).enqueue(eq(9001L), any(), anyString());
        verify(ticketService).issueForPaidOrder(any(), anyList());
    }
}
