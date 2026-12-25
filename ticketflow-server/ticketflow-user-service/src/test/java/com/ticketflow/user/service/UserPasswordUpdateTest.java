package com.ticketflow.user.service;

import com.ticketflow.user.dto.UserUpdatePasswordDto;
import com.ticketflow.user.entity.User;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.constant.Constant;
import com.ticketflow.user.mapper.UserMapper;
import com.ticketflow.user.mapper.UserMobileMapper;
import com.ticketflow.user.mapper.UserEmailMapper;
import com.ticketflow.idgenerator.UidGenerator;
import com.ticketflow.redis.session.UserSessionStore;
import com.ticketflow.threadlocal.BaseParameterHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.user.mapper.TicketUserMapper;
import com.ticketflow.composite.CompositeContainer;
import com.ticketflow.user.cache.operate.LoginErrorCountOperate;
import com.ticketflow.redisson.handler.BloomFilterHandler;

/**
 * 改密链路测试：原密码错误必须被拒绝，原密码正确才允许写入新哈希，并让旧会话立即失效。
 */
@ExtendWith(MockitoExtension.class)
class UserPasswordUpdateTest {

    @Mock
    private UserMapper userMapper;

    @Mock
    private UserSessionStore userSessionStore;

    private UserService userService;

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

    private static final Long USER_ID = 10086L;
    private static final String CURRENT_PASSWORD = "current-password";

    @BeforeEach
    void setUp() {
        userService = new UserService(userMapper, mock(UserMobileMapper.class), mock(UserEmailMapper.class), mock(UidGenerator.class), mock(RedisCache.class), userSessionStore, mock(TicketUserMapper.class), mock(BloomFilterHandler.class), mock(CompositeContainer.class), mock(UserChannelDataService.class), mock(LoginErrorCountOperate.class), mock(CaptchaVerifier.class));
        BaseParameterHolder.setParameter(Constant.CODE, "ticketflow");
    }

    @AfterEach
    void tearDown() {
        BaseParameterHolder.removeParameterMap();
    }

    private User currentUser() {
        User user = new User();
        user.setId(USER_ID);
        user.setPassword(encoder.encode(CURRENT_PASSWORD));
        return user;
    }

    @Test
    void wrongOldPasswordIsRejected() {
        when(userMapper.selectById(USER_ID)).thenReturn(currentUser());
        UserUpdatePasswordDto dto = new UserUpdatePasswordDto();
        dto.setId(USER_ID);
        dto.setOldPassword("wrong-password");
        dto.setPassword("brand-new-password");

        TicketFlowFrameException exception = assertThrows(TicketFlowFrameException.class, () -> userService.updatePassword(dto));
        assertEquals(BaseCode.NAME_PASSWORD_ERROR.getCode(), exception.getCode());
        verify(userMapper, never()).updateById(any(User.class));
    }

    @Test
    void correctOldPasswordWritesNewHash() {
        when(userMapper.selectById(USER_ID)).thenReturn(currentUser());
        UserUpdatePasswordDto dto = new UserUpdatePasswordDto();
        dto.setId(USER_ID);
        dto.setOldPassword(CURRENT_PASSWORD);
        dto.setPassword("brand-new-password");

        userService.updatePassword(dto);

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userMapper).updateById(captor.capture());
        String stored = captor.getValue().getPassword();
        assertNotEquals("brand-new-password", stored);
        assertTrue(encoder.matches("brand-new-password", stored));
        // 改密后旧 token 必须立即失效，否则未撤销的会话仍能冒充本人
        verify(userSessionStore).invalidate("ticketflow", USER_ID);
    }
}
