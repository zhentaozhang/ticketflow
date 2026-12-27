package com.ticketflow.gateway.service;

import com.ticketflow.core.SpringUtil;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.jwt.TokenUtil;
import com.ticketflow.redis.session.UserSessionStore;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 网关 Token 服务测试：解析出 userId、subject 无 userId 返回 null、非法 token 拒绝。
 */
@ExtendWith(MockitoExtension.class)
class TokenServiceTest {

    private static final String SECRET = "test-token-secret";

    @Mock
    private UserSessionStore userSessionStore;

    @InjectMocks
    private TokenService tokenService;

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

    @Test
    void parseTokenShouldExtractUserIdFromSubject() {
        String token = TokenUtil.createToken("user-1", "{\"userId\":\"user-1\"}", 60000L, SECRET);

        assertEquals("user-1", tokenService.parseToken(token, SECRET));
    }

    @Test
    void parseTokenShouldReturnNullWhenSubjectHasNoUserId() {
        String token = TokenUtil.createToken("user-1", "{\"name\":\"someone\"}", 60000L, SECRET);

        assertNull(tokenService.parseToken(token, SECRET));
    }

    @Test
    void parseTokenShouldRejectInvalidToken() {
        assertThrows(TicketFlowFrameException.class, () -> tokenService.parseToken("not-a-token", SECRET));
    }

    // 会话校验（JWT 合法但 Redis 会话缺失/被伪造、非数字 userId 不打 Redis）在
    // TokenServiceSessionTest 中覆盖，那边断言更强（校验错误码 + verifyNoInteractions），此处不再重复。
}
