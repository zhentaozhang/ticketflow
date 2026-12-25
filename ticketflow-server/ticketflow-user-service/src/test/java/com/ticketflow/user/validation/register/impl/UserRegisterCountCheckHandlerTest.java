package com.ticketflow.user.validation.register.impl;

import com.ticketflow.contract.dto.UserRegisterDto;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.user.service.RegisterMobileLimiter;
import com.ticketflow.user.service.RequestCounter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 注册频控两道闸：本机每秒峰值（RequestCounter）+ 手机号单日次数（RegisterMobileLimiter）。
 * <p>
 * 后者是被漏掉的那一道——只靠 JVM 每秒计数器时，同一手机号在跨副本、跨秒的维度上完全无限制。
 */
@ExtendWith(MockitoExtension.class)
class UserRegisterCountCheckHandlerTest {

    @Mock
    private RequestCounter requestCounter;

    @Mock
    private RegisterMobileLimiter registerMobileLimiter;

    private UserRegisterCountCheckHandler handler;

    @BeforeEach
    void setUp() {
        handler = new UserRegisterCountCheckHandler(registerMobileLimiter, requestCounter);
    }

    @Test
    void executeShouldThrowWhenLocalRequestCounterLimited() {
        when(requestCounter.onRequest()).thenReturn(true);

        TicketFlowFrameException exception = org.junit.jupiter.api.Assertions.assertThrows(
                TicketFlowFrameException.class, () -> handler.execute(new UserRegisterDto()));

        assertEquals(BaseCode.USER_REGISTER_FREQUENCY.getCode(), exception.getCode());
    }

    @Test
    void executeShouldThrowWhenMobileDailyLimitExceeded() {
        when(requestCounter.onRequest()).thenReturn(false);
        when(registerMobileLimiter.isOverLimit(anyString())).thenReturn(true);
        UserRegisterDto dto = new UserRegisterDto();
        dto.setMobile("13800000000");

        TicketFlowFrameException exception = org.junit.jupiter.api.Assertions.assertThrows(
                TicketFlowFrameException.class, () -> handler.execute(dto));

        assertEquals(BaseCode.USER_REGISTER_FREQUENCY.getCode(), exception.getCode());
    }

    @Test
    void executeShouldPassWhenBothGatesAllow() {
        when(requestCounter.onRequest()).thenReturn(false);
        when(registerMobileLimiter.isOverLimit(anyString())).thenReturn(false);
        UserRegisterDto dto = new UserRegisterDto();
        dto.setMobile("13800000000");

        assertDoesNotThrow(() -> handler.execute(dto));
    }
}
