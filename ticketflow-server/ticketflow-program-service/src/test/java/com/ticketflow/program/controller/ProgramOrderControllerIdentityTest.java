package com.ticketflow.program.controller;

import com.ticketflow.constant.Constant;
import com.ticketflow.contract.dto.ProgramOrderCreateDto;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.program.strategy.ProgramOrderContext;
import com.ticketflow.program.strategy.ProgramOrderStrategy;
import com.ticketflow.threadlocal.BaseParameterHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 下单入口身份收敛测试：
 * 请求体里的 userId 一律被网关注入的登录身份覆盖，
 * 缺失登录身份时直接拒绝，避免"改个 userId 就能用别人的账号下单/占限购"。
 */
class ProgramOrderControllerIdentityTest {

    private ProgramOrderController controller;
    private ProgramOrderContext programOrderContext;
    private ProgramOrderStrategy strategy;

    @BeforeEach
    void setUp() {
        programOrderContext = mock(ProgramOrderContext.class);
        controller = new ProgramOrderController(programOrderContext);
        strategy = mock(ProgramOrderStrategy.class);
        when(programOrderContext.get(any())).thenReturn(strategy);
        when(strategy.createOrder(any())).thenReturn("order-no");
        BaseParameterHolder.setParameter(Constant.USER_ID, "10086");
    }

    @AfterEach
    void tearDown() {
        BaseParameterHolder.removeParameterMap();
    }

    private ProgramOrderCreateDto bodyWithUserId(Long bodyUserId) {
        ProgramOrderCreateDto dto = new ProgramOrderCreateDto();
        dto.setProgramId(1L);
        dto.setUserId(bodyUserId);
        dto.setTicketUserIdList(List.of(2L));
        dto.setTicketCategoryId(3L);
        dto.setTicketCount(1);
        return dto;
    }

    @Test
    void bodyUserIdIsOverwrittenByGatewayIdentity() {
        ProgramOrderCreateDto dto = bodyWithUserId(999999L);
        controller.createV2(dto, null);

        ArgumentCaptor<ProgramOrderCreateDto> captor = ArgumentCaptor.forClass(ProgramOrderCreateDto.class);
        verify(strategy).createOrder(captor.capture());
        assertEquals(10086L, captor.getValue().getUserId());
    }

    @Test
    void missingLoginIdentityIsRejected() {
        BaseParameterHolder.removeParameterMap();
        ProgramOrderCreateDto dto = bodyWithUserId(999999L);

        TicketFlowFrameException exception = assertThrows(TicketFlowFrameException.class, () -> controller.createV2(dto, null));
        assertEquals(BaseCode.USER_NOT_LOGIN.getCode(), exception.getCode());
    }

    @Test
    void waitingRoomEnabledRequiresValidAdmissionPass() {
        com.ticketflow.program.waitingroom.WaitingRoomService waitingRoomService =
                mock(com.ticketflow.program.waitingroom.WaitingRoomService.class);
        when(waitingRoomService.isEnabled()).thenReturn(true);
        when(waitingRoomService.consumePass(1L, "10086", "bad")).thenReturn(false);
        org.springframework.test.util.ReflectionTestUtils.setField(
                controller, "waitingRoomService", waitingRoomService);

        TicketFlowFrameException exception = assertThrows(TicketFlowFrameException.class,
                () -> controller.createV2(bodyWithUserId(999999L), "bad"));
        assertEquals(BaseCode.WAITING_ROOM_REQUIRED.getCode(), exception.getCode());
    }
}
