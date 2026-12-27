package com.ticketflow.jwt;

import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * JWT 工具测试：签发后可解析出 subject，非法或过期 token 统一抛 TokenExpire。
 */
class TokenUtilTest {

    private static final String SECRET = "test-secret-key-0123456789";

    @Test
    void createThenParse_returnsSubject() {
        String info = "{\"userId\":\"1\",\"channelCode\":\"0001\"}";

        String token = TokenUtil.createToken("1", info, 60_000L, SECRET);
        String subject = TokenUtil.parseToken(token, SECRET);

        assertEquals(info, subject);
    }

    @Test
    void parse_invalidOrExpiredTokenAlwaysThrowsTokenExpire() {
        String token = TokenUtil.createToken("1", "info", 60_000L, SECRET);
        List<Executable> invalidCalls = List.of(
                () -> TokenUtil.parseToken(TokenUtil.createToken("1", "info", 0L, SECRET), SECRET),
                () -> TokenUtil.parseToken(token, "another-secret-key"),
                () -> TokenUtil.parseToken(token + "tampered", SECRET),
                () -> TokenUtil.parseToken("not-a-jwt", SECRET),
                () -> TokenUtil.parseToken(null, SECRET),
                () -> TokenUtil.parseToken("", SECRET));

        for (Executable call : invalidCalls) {
            TicketFlowFrameException exception = assertThrows(TicketFlowFrameException.class, call);
            assertEquals(BaseCode.TOKEN_EXPIRE.getCode(), exception.getCode());
        }
    }
}
