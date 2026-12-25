package com.ticketflow.user.validation.register.impl;

import com.ticketflow.contract.dto.UserRegisterDto;
import com.ticketflow.enums.CompositeCheckType;
import com.ticketflow.user.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class UserExistCheckHandlerTest {

    @Mock
    private UserService userService;

    private UserExistCheckHandler handler;

    @BeforeEach
    void setUp() {
        handler = new UserExistCheckHandler(userService);
    }

    @Test
    void executeShouldDelegateToUserServiceDoExist() {
        UserRegisterDto dto = new UserRegisterDto();
        dto.setMobile("13800000000");

        handler.execute(dto);

        verify(userService).doExist("13800000000");
    }

    @Test
    void shouldBePartOfRegisterCheckChain() {
        assertEquals(CompositeCheckType.USER_REGISTER_CHECK.getValue(), handler.type());
        assertEquals(2, handler.executeOrder());
        assertEquals(2, handler.executeTier());
    }
}
