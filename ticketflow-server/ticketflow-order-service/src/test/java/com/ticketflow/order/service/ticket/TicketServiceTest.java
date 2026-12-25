package com.ticketflow.order.service.ticket;


import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ticketflow.order.dto.TicketVerifyDto;
import com.ticketflow.order.entity.Order;
import com.ticketflow.order.entity.OrderTicketUser;
import com.ticketflow.order.entity.Ticket;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.order.mapper.TicketMapper;
import com.ticketflow.idgenerator.UidGenerator;
import com.ticketflow.order.vo.TicketVo;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 出票与核销：重点验证票面 HMAC 能验真、篡改必失败、重复核销幂等。
 */
@ExtendWith(MockitoExtension.class)
class TicketServiceTest {

    @Mock
    private TicketMapper ticketMapper;
    @Mock
    private OrderMapper orderMapper;
    @Mock
    private UidGenerator uidGenerator;
    @Mock
    private MeterRegistry meterRegistry;
    private TicketSigningKeyProvider signingKeyProvider;

    @InjectMocks
    private TicketService ticketService;

    private static final Long ORDER_NUMBER = 1001L;
    private static final Long SEAT_ID = 3001L;

    @BeforeEach
    void setUp() {
        signingKeyProvider = new TicketSigningKeyProvider(
                "unit-test-secret", "", "", true, "it");
        signingKeyProvider.initialize();
        ReflectionTestUtils.setField(ticketService, "signingKeyProvider", signingKeyProvider);
        // Lambda 条件构造器需要 MyBatis-Plus 的实体元数据，纯单测环境不会自动初始化
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Ticket.class);
    }

    @Test
    void 支付成功出票并生成可验真的二维码() {
        Order order = buildOrder();
        OrderTicketUser ticketUser = buildTicketUser();
        when(uidGenerator.getUid()).thenReturn(11L, 22L);
        when(ticketMapper.selectList(any())).thenReturn(List.of());
        when(ticketMapper.insert(any(Ticket.class))).thenReturn(1);

        List<Ticket> tickets = ticketService.issueForPaidOrder(order, List.of(ticketUser));

        assertEquals(1, tickets.size());
        assertNotNull(tickets.get(0).getQrCode());

        ArgumentCaptor<Ticket> captor = ArgumentCaptor.forClass(Ticket.class);
        verify(ticketMapper).insert(captor.capture());
        assertEquals(ORDER_NUMBER, captor.getValue().getOrderNumber());
        assertEquals(SEAT_ID, captor.getValue().getSeatId());
    }

    @Test
    void 核销时验签通过并推进状态() {
        Ticket ticket = buildTicket(1);
        when(ticketMapper.selectOne(any())).thenReturn(ticket);
        when(orderMapper.selectOne(any())).thenReturn(orderWithStatus(OrderStatus.PAY));
        when(ticketMapper.update(isNull(), any(Wrapper.class))).thenReturn(1);

        TicketVerifyDto dto = new TicketVerifyDto();
        dto.setQrCode(ticket.getQrCode());
        dto.setVerifyBy("gate-1");

        TicketVo vo = ticketService.verify(dto, "gate-1");

        assertNotNull(vo);
        verify(ticketMapper).update(isNull(), any(Wrapper.class));
    }

    @Test
    void 已核销的票重复扫码按幂等返回不再次更新() {
        Ticket ticket = buildTicket(2);
        when(ticketMapper.selectOne(any())).thenReturn(ticket);
        when(orderMapper.selectOne(any())).thenReturn(orderWithStatus(OrderStatus.PAY));

        TicketVerifyDto dto = new TicketVerifyDto();
        dto.setQrCode(ticket.getQrCode());
        dto.setVerifyBy("gate-1");

        TicketVo vo = ticketService.verify(dto, "gate-1");

        assertEquals(2, vo.getVerifyStatus());
        verify(ticketMapper, never()).update(any(), any());
    }

    @Test
    void 篡改二维码必须验签失败() {
        Ticket ticket = buildTicket(1);
        String qrCode = ticket.getQrCode();
        String tampered = qrCode.substring(0, qrCode.length() - 1)
                + (qrCode.endsWith("a") ? "b" : "a");

        TicketVerifyDto dto = new TicketVerifyDto();
        dto.setQrCode(tampered);
        dto.setVerifyBy("gate-1");

        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> ticketService.verify(dto, "gate-1"));
        assertEquals(BaseCode.TICKET_SIGNATURE_INVALID.getCode(), e.getCode());
    }

    @Test
    void 三段票面必须被拒绝() {
        // 票面格式只有一种：keyId|ticketNo|orderNumber|signature。
        // 出票唯一入口只产出 4 段，没有 3 段的历史票面，解析必须拒绝 3 段。
        String threeSegment = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString("11|1000001|abc123".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        TicketVerifyDto dto = new TicketVerifyDto();
        dto.setQrCode(threeSegment);
        dto.setVerifyBy("gate-1");

        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> ticketService.verify(dto, "gate-1"));
        assertEquals(BaseCode.TICKET_SIGNATURE_INVALID.getCode(), e.getCode());
        // 3 段票面不该走到查库
        verify(ticketMapper, never()).selectOne(any());
    }

    @Test
    void 已退款订单的票必须被拒绝核销() {
        Ticket ticket = buildTicket(1);
        when(ticketMapper.selectOne(any())).thenReturn(ticket);
        when(orderMapper.selectOne(any())).thenReturn(orderWithStatus(OrderStatus.REFUND));

        TicketVerifyDto dto = new TicketVerifyDto();
        dto.setQrCode(ticket.getQrCode());
        dto.setVerifyBy("gate-1");

        TicketFlowFrameException e = assertThrows(TicketFlowFrameException.class,
                () -> ticketService.verify(dto, "gate-1"));
        assertEquals(BaseCode.TICKET_ALREADY_VERIFIED.getCode(), e.getCode());
        verify(ticketMapper, never()).update(isNull(), any(Wrapper.class));
    }

    @Test
    void 已取消订单的票必须被拒绝核销() {
        Ticket ticket = buildTicket(1);
        when(ticketMapper.selectOne(any())).thenReturn(ticket);
        when(orderMapper.selectOne(any())).thenReturn(orderWithStatus(OrderStatus.CANCEL));

        TicketVerifyDto dto = new TicketVerifyDto();
        dto.setQrCode(ticket.getQrCode());
        dto.setVerifyBy("gate-1");

        assertThrows(TicketFlowFrameException.class, () -> ticketService.verify(dto, "gate-1"));
        verify(ticketMapper, never()).update(isNull(), any(Wrapper.class));
    }

    @Test
    void 订单不存在时票面不得核销() {
        Ticket ticket = buildTicket(1);
        when(ticketMapper.selectOne(any())).thenReturn(ticket);
        when(orderMapper.selectOne(any())).thenReturn(null);

        TicketVerifyDto dto = new TicketVerifyDto();
        dto.setQrCode(ticket.getQrCode());
        dto.setVerifyBy("gate-1");

        assertThrows(TicketFlowFrameException.class, () -> ticketService.verify(dto, "gate-1"));
        verify(ticketMapper, never()).update(isNull(), any(Wrapper.class));
    }

    @Test
    void 作废只影响未核销的票() {
        when(ticketMapper.update(isNull(), any(Wrapper.class))).thenReturn(2);

        int rows = ticketService.voidTicketsByOrderNumbers(List.of(ORDER_NUMBER));

        assertEquals(2, rows);
        verify(ticketMapper).update(isNull(), any(Wrapper.class));
    }

    private Order orderWithStatus(OrderStatus orderStatus) {
        Order order = buildOrder();
        order.setOrderStatus(orderStatus.getCode());
        return order;
    }

    private Order buildOrder() {
        Order order = new Order();
        order.setOrderNumber(ORDER_NUMBER);
        order.setUserId(1L);
        order.setProgramId(10L);
        return order;
    }

    private OrderTicketUser buildTicketUser() {
        OrderTicketUser ticketUser = new OrderTicketUser();
        ticketUser.setOrderNumber(ORDER_NUMBER);
        ticketUser.setTicketUserId(4001L);
        ticketUser.setSeatId(SEAT_ID);
        ticketUser.setTicketCategoryId(200L);
        ticketUser.setSeatInfo("1排1列");
        return ticketUser;
    }

    /**
     * 复用真实出票逻辑生成二维码，避免在测试里复制一份签名算法（复制等于没测）。
     */
    private Ticket buildTicket(int verifyStatus) {
        when(uidGenerator.getUid()).thenReturn(11L, 22L);
        when(ticketMapper.selectList(any())).thenReturn(List.of());
        when(ticketMapper.insert(any(Ticket.class))).thenReturn(1);
        Ticket ticket = ticketService.issueForPaidOrder(buildOrder(), List.of(buildTicketUser())).get(0);
        ticket.setVerifyStatus(verifyStatus);
        return ticket;
    }
}
