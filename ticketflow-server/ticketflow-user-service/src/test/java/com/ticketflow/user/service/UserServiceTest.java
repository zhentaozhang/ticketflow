package com.ticketflow.user.service;

import com.alibaba.fastjson.JSONObject;
import com.ticketflow.idgenerator.UidGenerator;
import com.ticketflow.core.SpringUtil;
import com.ticketflow.user.dto.UserAuthenticationDto;
import com.ticketflow.user.dto.UserLoginDto;
import com.ticketflow.user.dto.UserLogoutDto;
import com.ticketflow.user.dto.UserRegisterDto;
import com.ticketflow.user.dto.UserUpdateDto;
import com.ticketflow.user.dto.UserUpdateEmailDto;
import com.ticketflow.user.dto.UserUpdateMobileDto;
import com.ticketflow.user.entity.User;
import com.ticketflow.user.entity.UserEmail;
import com.ticketflow.user.entity.UserMobile;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.redisson.handler.BloomFilterHandler;
import com.ticketflow.composite.CompositeContainer;
import com.ticketflow.jwt.TokenUtil;
import com.ticketflow.user.mapper.TicketUserMapper;
import com.ticketflow.user.mapper.UserEmailMapper;
import com.ticketflow.user.mapper.UserMapper;
import com.ticketflow.user.mapper.UserMobileMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.user.cache.operate.LoginErrorCountOperate;
import com.ticketflow.contract.vo.GetChannelDataVo;
import com.ticketflow.user.vo.UserLoginVo;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 用户服务测试：注册落库与失败补偿、布隆判重、登录失败计数与验证码/会话等流程约束。
 */
@ExtendWith(MockitoExtension.class)
class UserServiceTest {

    private static final String SECRET = "test-token-secret";

    @Mock
    private UserMapper userMapper;

    @Mock
    private UserMobileMapper userMobileMapper;

    @Mock
    private UserEmailMapper userEmailMapper;

    @Mock
    private UidGenerator uidGenerator;

    @Mock
    private RedisCache redisCache;

    @Mock
    private com.ticketflow.redis.session.UserSessionStore userSessionStore;

    @Mock
    private TicketUserMapper ticketUserMapper;

    @Mock
    private BloomFilterHandler bloomFilterHandler;

    @Mock
    private CompositeContainer compositeContainer;

    @Mock
    private UserChannelDataService channelDataService;

    @Mock
    private LoginErrorCountOperate loginErrorCountOperate;

    /**
     * 验证码校验器：登录会调它。
     * <p>
     * 单测用 mock 而不是真实实现——真实实现要查 Redis、调验证码框架，
     * 那是 CaptchaVerifierTest 的责任；这里只关心"登录流程有没有调用校验"。
     */
    @Mock
    private CaptchaVerifier captchaVerifier;

    private UserService userService;

    private final org.springframework.security.crypto.password.PasswordEncoder passwordEncoder =
            new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder();

    @BeforeAll
    static void initSpringUtil() {
        ConfigurableApplicationContext context = mock(ConfigurableApplicationContext.class);
        when(context.getEnvironment()).thenReturn(mock(ConfigurableEnvironment.class));
        new SpringUtil().initialize(context);
    }

    @AfterAll
    static void clearSpringUtil() {
        new SpringUtil().initialize(null);
    }

    @BeforeEach
    void setUp() {
        userService = new UserService(userMapper, userMobileMapper, userEmailMapper, uidGenerator, redisCache, userSessionStore, ticketUserMapper, bloomFilterHandler, compositeContainer, channelDataService, loginErrorCountOperate, captchaVerifier);
        ReflectionTestUtils.setField(userService, "tokenExpireTime", 40L);
    }

    @Test
    void registerShouldInsertUserMobileAndAddToBloom() {
        when(uidGenerator.getUid()).thenReturn(100L, 101L);
        UserRegisterDto dto = new UserRegisterDto();
        dto.setMobile("13800000000");
        dto.setPassword("pwd");

        boolean result = userService.register(dto);

        assertTrue(result);
        verify(compositeContainer).execute(any(String.class), eq(dto));
        org.mockito.ArgumentCaptor<User> userCaptor = org.mockito.ArgumentCaptor.forClass(User.class);
        verify(userMapper).insert(userCaptor.capture());
        assertEquals(100L, userCaptor.getValue().getId());
        assertTrue(userCaptor.getValue().getPassword() != null
                && !"pwd".equals(userCaptor.getValue().getPassword()));
        org.mockito.ArgumentCaptor<UserMobile> userMobileCaptor = org.mockito.ArgumentCaptor.forClass(UserMobile.class);
        verify(userMobileMapper).insert(userMobileCaptor.capture());
        assertEquals(101L, userMobileCaptor.getValue().getId());
        assertEquals(100L, userMobileCaptor.getValue().getUserId());
        assertEquals("13800000000", userMobileCaptor.getValue().getMobile());
        verify(bloomFilterHandler).add("13800000000");
    }

    @Test
    void registerWhenUserInsertFailsShouldCompensateDeleteUserMobile() {
        when(uidGenerator.getUid()).thenReturn(100L, 101L);
        UserRegisterDto dto = new UserRegisterDto();
        dto.setMobile("13800000000");
        dto.setPassword("pwd");

        doThrow(new RuntimeException("DB error")).when(userMapper).insert(any(User.class));

        RuntimeException e = assertThrows(RuntimeException.class, () -> userService.register(dto));
        assertEquals("DB error", e.getMessage());

        verify(userMobileMapper).insert(any(UserMobile.class));
        verify(userMobileMapper).deleteById(101L);
        verify(bloomFilterHandler, never()).add(anyString());
    }

    @Test
    void doExistShouldPassWhenBloomMiss() {
        when(bloomFilterHandler.contains("13800000000")).thenReturn(false);

        userService.doExist("13800000000");

        verify(userMobileMapper, never()).selectOne(any());
    }

    @Test
    void doExistShouldThrowWhenMobileRegistered() {
        when(bloomFilterHandler.contains("13800000000")).thenReturn(true);
        when(userMobileMapper.selectOne(any())).thenReturn(new UserMobile());

        TicketFlowFrameException exception = assertThrows(TicketFlowFrameException.class,
                () -> userService.doExist("13800000000"));

        // 精确到"手机号已注册"，前端才能提示"请直接登录"；泛化的"用户已存在"给不出可操作信息
        assertEquals(BaseCode.USER_MOBILE_EXIST.getCode(), exception.getCode());
    }

    @Test
    void doExistShouldPassWhenBloomHitButDbMiss() {
        // 布隆过滤器存在假阳性：命中不代表一定注册过，必须回查 DB 后才能判定占用。
        // 此用例锁定「命中但 DB 落空必须放行」这一语义，否则假阳性会变成注册被误拒。
        when(bloomFilterHandler.contains("13800000000")).thenReturn(true);
        when(userMobileMapper.selectOne(any())).thenReturn(null);

        assertDoesNotThrow(() -> userService.doExist("13800000000"));
    }

    @Test
    void loginShouldThrowWhenBothMobileAndEmailEmpty() {
        UserLoginDto dto = new UserLoginDto();

        TicketFlowFrameException exception = assertThrows(TicketFlowFrameException.class,
                () -> userService.login(dto));

        assertEquals(BaseCode.USER_MOBILE_AND_EMAIL_NOT_EXIST.getCode(), exception.getCode());
    }

    @Test
    void loginShouldThrowWhenMobileErrorCountExceeded() {
        when(redisCache.get(any(), eq(String.class))).thenReturn("5");
        UserLoginDto dto = new UserLoginDto();
        dto.setCode("2");
        dto.setMobile("13800000000");
        dto.setPassword("pwd");

        TicketFlowFrameException exception = assertThrows(TicketFlowFrameException.class,
                () -> userService.login(dto));

        assertEquals(BaseCode.MOBILE_ERROR_COUNT_TOO_MANY.getCode(), exception.getCode());
    }

    @Test
    void loginShouldThrowAndRecordWhenMobileNotRegistered() {
        when(userMobileMapper.selectOne(any())).thenReturn(null);
        UserLoginDto dto = new UserLoginDto();
        dto.setCode("2");
        dto.setMobile("13800000000");
        dto.setPassword("pwd");

        TicketFlowFrameException exception = assertThrows(TicketFlowFrameException.class,
                () -> userService.login(dto));

        assertEquals(BaseCode.USER_MOBILE_EMPTY.getCode(), exception.getCode());
        verify(loginErrorCountOperate).loginErrorCount(any(), eq(60L));
    }

    @Test
    void loginShouldThrowWhenPasswordMismatch() {
        UserMobile userMobile = new UserMobile();
        userMobile.setUserId(100L);
        when(userMobileMapper.selectOne(any())).thenReturn(userMobile);
        User user = new User();
        user.setId(100L);
        user.setPassword(passwordEncoder.encode("pwd"));
        when(userMapper.selectById(100L)).thenReturn(user);
        UserLoginDto dto = new UserLoginDto();
        dto.setCode("2");
        dto.setMobile("13800000000");
        dto.setPassword("wrong");

        TicketFlowFrameException exception = assertThrows(TicketFlowFrameException.class,
                () -> userService.login(dto));

        assertEquals(BaseCode.NAME_PASSWORD_ERROR.getCode(), exception.getCode());
        // 密码错误也必须累计失败次数
        verify(loginErrorCountOperate).loginErrorCount(any(), eq(60L));
    }

    @Test
    void loginShouldSucceedAndPersistSessionAndReturnParsableToken() {
        UserMobile userMobile = new UserMobile();
        userMobile.setUserId(100L);
        User user = new User();
        user.setId(100L);
        user.setPassword(passwordEncoder.encode("pwd"));
        when(userMobileMapper.selectOne(any())).thenReturn(userMobile);
        when(userMapper.selectById(100L)).thenReturn(user);
        when(uidGenerator.getUid()).thenReturn(999L);
        stubChannelDataFallback();

        UserLoginDto dto = new UserLoginDto();
        dto.setCode("2");
        dto.setMobile("13800000000");
        dto.setPassword("pwd");

        UserLoginVo result = userService.login(dto);

        assertEquals(100L, result.getUserId());
        // 会话改由 UserSessionStore 写入（外层带 HMAC 签名），负载仍是脱敏后的 User
        verify(userSessionStore).save(eq("2"), eq(100L), org.mockito.Mockito.argThat(u -> u instanceof User cached && java.util.Objects.equals(cached.getId(), 100L) && cached.getPassword() == null), eq(40L), eq(TimeUnit.MINUTES));
        String userId = JSONObject.parseObject(TokenUtil.parseToken(result.getToken(), SECRET)).getString("userId");
        assertEquals("100", userId);
    }

    @Test
    void loginWithEmailShouldThrowAndRecordWhenEmailNotRegistered() {
        when(userEmailMapper.selectOne(any())).thenReturn(null);
        UserLoginDto dto = new UserLoginDto();
        dto.setCode("2");
        dto.setEmail("someone@test.com");
        dto.setPassword("pwd");

        TicketFlowFrameException exception = assertThrows(TicketFlowFrameException.class,
                () -> userService.login(dto));

        assertEquals(BaseCode.USER_EMAIL_NOT_EXIST.getCode(), exception.getCode());
        verify(loginErrorCountOperate).loginErrorCount(any(), eq(60L));
    }

    @Test
    void createTokenShouldBeParsableAndContainUserId() {
        when(uidGenerator.getUid()).thenReturn(999L);

        String token = userService.createToken(100L, SECRET);

        String subject = TokenUtil.parseToken(token, SECRET);
        assertEquals("100", JSONObject.parseObject(subject).getString("userId"));
    }

    @Test
    void logoutShouldDeleteRedisSession() {
        when(uidGenerator.getUid()).thenReturn(999L);
        stubChannelDataFallback();
        String token = userService.createToken(100L, SECRET);

        UserLogoutDto dto = new UserLogoutDto();
        dto.setCode("2");
        dto.setToken(token);

        boolean result = userService.logout(dto);

        assertTrue(result);
        // 登出走 UserSessionStore.invalidate，保证 key 构造只有一处
        verify(userSessionStore).invalidate("2", 100L);
    }

    @Test
    void getChannelDataByCodeShouldPreferRedisCache() {
        GetChannelDataVo channel = new GetChannelDataVo();
        channel.setCode("2");
        when(redisCache.get(any(), eq(GetChannelDataVo.class))).thenReturn(channel);

        GetChannelDataVo result = userService.getChannelDataByCode("2");

        assertEquals(channel, result);
        verifyNoInteractions(channelDataService);
    }

    @Test
    void getChannelDataByCodeShouldFallbackToClientWhenCacheMiss() {
        stubChannelDataFallback();

        GetChannelDataVo result = userService.getChannelDataByCode("2");

        assertEquals("2", result.getCode());
        verify(channelDataService).getSecretByCode(any());
    }

    @Test
    void updateShouldThrowWhenUserNotExist() {
        when(userMapper.selectById(100L)).thenReturn(null);
        UserUpdateDto dto = new UserUpdateDto();
        dto.setId(100L);

        TicketFlowFrameException exception = assertThrows(TicketFlowFrameException.class,
                () -> userService.update(dto));

        assertEquals(BaseCode.USER_EMPTY.getCode(), exception.getCode());
    }

    @Test
    void authenticationShouldThrowWhenAlreadyAuthenticated() {
        User user = new User();
        user.setRelAuthenticationStatus(1);
        when(userMapper.selectById(100L)).thenReturn(user);
        UserAuthenticationDto dto = new UserAuthenticationDto();
        dto.setId(100L);

        TicketFlowFrameException exception = assertThrows(TicketFlowFrameException.class,
                () -> userService.authentication(dto));

        assertEquals(BaseCode.USER_AUTHENTICATION.getCode(), exception.getCode());
    }

    @Test
    void updateMobile_新旧手机号相同_幂等返回不执行写操作() {
        User user = new User();
        user.setId(100L);
        user.setMobile("13800000000");
        when(userMapper.selectById(100L)).thenReturn(user);

        UserUpdateMobileDto dto = new UserUpdateMobileDto();
        dto.setId(100L);
        dto.setMobile("13800000000");

        userService.updateMobile(dto);

        verify(userMobileMapper, never()).insert(any(UserMobile.class));
        verify(userMapper, never()).updateById(any(User.class));
    }

    @Test
    void updateMobile_新手机号已存在_抛USER_EXIST且不修改任何表() {
        User user = new User();
        user.setId(100L);
        user.setMobile("13800000000");
        when(userMapper.selectById(100L)).thenReturn(user);
        when(bloomFilterHandler.contains("13900000000")).thenReturn(true);
        UserMobile existMobile = new UserMobile();
        existMobile.setMobile("13900000000");
        when(userMobileMapper.selectOne(any())).thenReturn(existMobile);

        UserUpdateMobileDto dto = new UserUpdateMobileDto();
        dto.setId(100L);
        dto.setMobile("13900000000");

        TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                () -> userService.updateMobile(dto));
        assertEquals(BaseCode.USER_MOBILE_EXIST.getCode(), ex.getCode());

        verify(userMobileMapper, never()).insert(any(UserMobile.class));
        verify(userMapper, never()).updateById(any(User.class));
    }

    @Test
    void updateMobile_成功换绑_凭证先行且删除旧凭证() {
        User user = new User();
        user.setId(100L);
        user.setMobile("13800000000");
        when(userMapper.selectById(100L)).thenReturn(user);
        when(bloomFilterHandler.contains("13900000000")).thenReturn(false);
        when(uidGenerator.getUid()).thenReturn(888L);

        UserUpdateMobileDto dto = new UserUpdateMobileDto();
        dto.setId(100L);
        dto.setMobile("13900000000");

        userService.updateMobile(dto);

        verify(userMobileMapper).insert(any(UserMobile.class));
        verify(userMapper).updateById(any(User.class));
        verify(userMobileMapper).delete(any());
        verify(bloomFilterHandler).add("13900000000");
    }

    @Test
    void updateMobile_主表更新失败_逆向补偿删除新手机凭证() {
        User user = new User();
        user.setId(100L);
        user.setMobile("13800000000");
        when(userMapper.selectById(100L)).thenReturn(user);
        when(bloomFilterHandler.contains("13900000000")).thenReturn(false);
        when(uidGenerator.getUid()).thenReturn(888L);
        doThrow(new RuntimeException("DB update failed")).when(userMapper).updateById(any(User.class));

        UserUpdateMobileDto dto = new UserUpdateMobileDto();
        dto.setId(100L);
        dto.setMobile("13900000000");

        assertThrows(RuntimeException.class, () -> userService.updateMobile(dto));

        verify(userMobileMapper).insert(any(UserMobile.class));
        verify(userMobileMapper).deleteById(888L);
    }

    @Test
    void updateEmail_新旧邮箱相同_幂等返回不执行写操作() {
        User user = new User();
        user.setId(100L);
        user.setEmail("test@example.com");
        when(userMapper.selectById(100L)).thenReturn(user);

        UserUpdateEmailDto dto = new UserUpdateEmailDto();
        dto.setId(100L);
        dto.setEmail("test@example.com");

        userService.updateEmail(dto);

        verify(userEmailMapper, never()).insert(any(UserEmail.class));
        verify(userMapper, never()).updateById(any(User.class));
    }

    @Test
    void updateEmail_新邮箱已存在_抛USER_EXIST且不修改任何表() {
        User user = new User();
        user.setId(100L);
        user.setEmail("old@example.com");
        when(userMapper.selectById(100L)).thenReturn(user);
        UserEmail existEmail = new UserEmail();
        existEmail.setEmail("exist@example.com");
        when(userEmailMapper.selectOne(any())).thenReturn(existEmail);

        UserUpdateEmailDto dto = new UserUpdateEmailDto();
        dto.setId(100L);
        dto.setEmail("exist@example.com");

        TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                () -> userService.updateEmail(dto));
        assertEquals(BaseCode.USER_EMAIL_EXIST.getCode(), ex.getCode());

        verify(userEmailMapper, never()).insert(any(UserEmail.class));
        verify(userMapper, never()).updateById(any(User.class));
    }

    @Test
    void updateEmail_成功换绑_凭证先行且删除旧凭证() {
        User user = new User();
        user.setId(100L);
        user.setEmail("old@example.com");
        when(userMapper.selectById(100L)).thenReturn(user);
        when(userEmailMapper.selectOne(any())).thenReturn(null);
        when(uidGenerator.getUid()).thenReturn(777L);

        UserUpdateEmailDto dto = new UserUpdateEmailDto();
        dto.setId(100L);
        dto.setEmail("new@example.com");

        userService.updateEmail(dto);

        verify(userEmailMapper).insert(any(UserEmail.class));
        verify(userMapper).updateById(any(User.class));
        verify(userEmailMapper).delete(any());
    }

    @Test
    void updateEmail_主表更新失败_逆向补偿删除新邮箱凭证() {
        User user = new User();
        user.setId(100L);
        user.setEmail("old@example.com");
        when(userMapper.selectById(100L)).thenReturn(user);
        when(userEmailMapper.selectOne(any())).thenReturn(null);
        when(uidGenerator.getUid()).thenReturn(777L);
        doThrow(new RuntimeException("DB update failed")).when(userMapper).updateById(any(User.class));

        UserUpdateEmailDto dto = new UserUpdateEmailDto();
        dto.setId(100L);
        dto.setEmail("new@example.com");

        assertThrows(RuntimeException.class, () -> userService.updateEmail(dto));

        verify(userEmailMapper).insert(any(UserEmail.class));
        verify(userEmailMapper).deleteById(777L);
    }

    private void stubChannelDataFallback() {
        GetChannelDataVo channel = new GetChannelDataVo();
        channel.setCode("2");
        channel.setTokenSecret(SECRET);
        when(channelDataService.getSecretByCode(any())).thenReturn(channel);
    }
}
