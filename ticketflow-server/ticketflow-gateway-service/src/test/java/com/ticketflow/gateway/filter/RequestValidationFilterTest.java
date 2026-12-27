package com.ticketflow.gateway.filter;

import com.alibaba.fastjson.JSON;
import com.ticketflow.gateway.config.RequestTemporaryWrapper;
import com.ticketflow.exception.ArgumentException;
import com.ticketflow.gateway.config.GatewayProperty;
import com.ticketflow.gateway.ratelimit.RateLimiterProperty;
import com.ticketflow.gateway.service.GatewayChannelDataService;
import com.ticketflow.gateway.service.TokenService;
import com.ticketflow.gateway.service.GatewayUserVo;
import com.ticketflow.contract.vo.GetChannelDataVo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.RequestPath;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static com.ticketflow.constant.Constant.CODE;
import static com.ticketflow.constant.Constant.USER_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.ticketflow.gateway.ratelimit.RateLimiter;
import org.springframework.http.codec.ServerCodecConfigurer;

/**
 * 请求校验过滤器测试：剥离伪造身份头并注入权威值、受保护路径必须带 token、公开路径可选身份降级匿名、actuator 放行。
 */
@ExtendWith(MockitoExtension.class)
class RequestValidationFilterTest {

    private static final String SECRET = "test-token-secret";

    private RequestValidationFilter filter;

    @Mock
    private GatewayChannelDataService channelDataService;

    @Mock
    private TokenService tokenService;

    private GatewayProperty property;

    @BeforeEach
    void setUp() {
        property = new GatewayProperty();
        property.setCheckTokenPaths(new String[0]);
        property.setUserIdPaths(new String[0]);
        RateLimiterProperty rateLimiterProperty = new RateLimiterProperty();
        rateLimiterProperty.setRateSwitch(false);
        filter = new RequestValidationFilter(mock(ServerCodecConfigurer.class), channelDataService, tokenService,
                property, rateLimiterProperty, mock(RateLimiter.class));
    }

    /**
     * 回归用例：非 JSON 分支必须把注入头挂回 exchange。
     * request.mutate().headers(...) 必须 build()，否则消费者只作用在副本上，
     * 结果 code/userId 丢失、客户端伪造的 userId 原样透传给下游。
     */
    @Test
    void nonJsonRequestShouldInjectAuthoritativeHeadersAndDropForgedUserId() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .get("/program/detail")
                .header(CODE, "2")
                .header(USER_ID, "forged-user")
                .build());
        AtomicReference<ServerWebExchange> captured = new AtomicReference<>();

        filter.filter(exchange, ex -> {
            captured.set(ex);
            return Mono.empty();
        }).block();

        assertTrue(captured.get() != null, "非 JSON 请求必须继续进入路由链");
        HttpHeaders headers = captured.get().getRequest().getHeaders();
        assertNull(headers.getFirst(USER_ID), "未登录请求不得保留客户端伪造的 userId");
        assertEquals("2", headers.getFirst(CODE));
    }

    @Test
    void nonJsonRequestShouldForwardTokenUserId() {
        property.setUserIdPaths(new String[]{"/program/detail"});
        stubChannelData();
        GatewayUserVo user = new GatewayUserVo();
        user.setId("user-1");
        when(tokenService.getUser("mock-token", "2", SECRET)).thenReturn(user);

        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .get("/program/detail")
                .header(CODE, "2")
                .header("token", "mock-token")
                .header(USER_ID, "forged-user")
                .build());
        AtomicReference<ServerWebExchange> captured = new AtomicReference<>();

        filter.filter(exchange, ex -> {
            captured.set(ex);
            return Mono.empty();
        }).block();

        assertTrue(captured.get() != null);
        assertEquals("user-1", captured.get().getRequest().getHeaders().getFirst(USER_ID));
    }

    @Test
    void needCheckTokenShouldHonorConfiguredPaths() {
        property.setCheckTokenPaths(new String[]{"/user/**"});

        assertTrue(filter.needCheckToken("/user/login"));
        assertFalse(filter.needCheckToken("/program/list"));
    }

    /**
     * 请求体不再做 RSA 验签：任何 JSON body 都必须原样透传给下游。
     * 前端不发签名（私钥随 bundle 公开，签名不构成身份边界），
     * 若网关继续强制验签，所有带 body 的 POST（登录/下单/支付）都会被拒。
     */
    @Test
    void jsonBodyWithoutSignatureShouldPassThroughUnchanged() {
        Map<String, Object> body = new HashMap<>();
        body.put("mobile", "13800000000");
        body.put("password", "secret");
        String rawBody = JSON.toJSONString(body);

        ServerWebExchange exchange = mockExchange("/user/login", new HttpHeaders());
        RequestTemporaryWrapper wrapper = new RequestTemporaryWrapper();

        String result = filter.execute(wrapper, rawBody, exchange);

        assertEquals(rawBody, result, "请求体必须原样透传，不得被验签逻辑改写或丢失");
        assertNull(wrapper.getMap().get(USER_ID));
    }

    /**
     * 验签移除后 token 校验仍然是硬边界：受保护路径缺 token 必须拒绝。
     */
    @Test
    void protectedPathWithoutTokenShouldThrowArgumentEmpty() {
        property.setCheckTokenPaths(new String[]{"/user/**"});

        Map<String, Object> body = new HashMap<>();
        body.put(CODE, "2");

        ServerWebExchange exchange = mockExchange("/user/test", new HttpHeaders());
        RequestTemporaryWrapper wrapper = new RequestTemporaryWrapper();

        assertThrows(ArgumentException.class, () -> filter.execute(wrapper, JSON.toJSONString(body), exchange));
    }

    @Test
    void userIdPathShouldFetchUserWhenTokenCheckSkipped() {
        property.setUserIdPaths(new String[]{"/user/**"});
        stubChannelData();
        GatewayUserVo user = new GatewayUserVo();
        user.setId("user-1");
        when(tokenService.getUser("mock-token", "2", SECRET)).thenReturn(user);

        Map<String, Object> body = new HashMap<>();
        body.put(CODE, "2");

        HttpHeaders headers = new HttpHeaders();
        headers.add("token", "mock-token");
        ServerWebExchange exchange = mockExchange("/user/test", headers);
        RequestTemporaryWrapper wrapper = new RequestTemporaryWrapper();

        String result = filter.execute(wrapper, JSON.toJSONString(body), exchange);

        assertEquals(JSON.toJSONString(body), result);
        assertEquals("user-1", wrapper.getMap().get(USER_ID));
        verify(tokenService).getUser("mock-token", "2", SECRET);
    }

    @Test
    void userIdPathWithExpiredTokenShouldDegradeToAnonymous() {
        property.setUserIdPaths(new String[]{"/**/program/detail"});
        stubChannelData();
        when(tokenService.getUser("expired-token", "2", SECRET))
                .thenThrow(new com.ticketflow.exception.TicketFlowFrameException(
                        com.ticketflow.enums.BaseCode.LOGIN_USER_NOT_EXIST));

        Map<String, Object> body = new HashMap<>();
        body.put(CODE, "2");

        HttpHeaders headers = new HttpHeaders();
        headers.add("token", "expired-token");
        ServerWebExchange exchange = mockExchange("/ticketflow/program/program/detail", headers);
        RequestTemporaryWrapper wrapper = new RequestTemporaryWrapper();

        String result = filter.execute(wrapper, JSON.toJSONString(body), exchange);

        assertEquals(JSON.toJSONString(body), result);
        assertNull(wrapper.getMap().get(USER_ID));
        assertEquals("2", wrapper.getMap().get(CODE));
    }

    @Test
    void nonJsonBodyWithoutSignatureShouldStillPassThrough() {
        ServerWebExchange exchange = mockExchange("/program/list", new HttpHeaders());
        RequestTemporaryWrapper wrapper = new RequestTemporaryWrapper();

        String result = filter.execute(wrapper, "", exchange);

        assertEquals("", result);
        assertNull(wrapper.getMap().get("body"));
    }

    @Test
    void filterShouldDirectlyBypassActuatorEndpoints() {
        ServerWebExchange exchange = mock(ServerWebExchange.class);
        ServerHttpRequest request = mock(ServerHttpRequest.class);
        when(exchange.getRequest()).thenReturn(request);
        when(request.getPath()).thenReturn(RequestPath.parse(URI.create("/actuator/prometheus"), ""));

        org.springframework.cloud.gateway.filter.GatewayFilterChain chain = mock(org.springframework.cloud.gateway.filter.GatewayFilterChain.class);
        when(chain.filter(exchange)).thenReturn(reactor.core.publisher.Mono.empty());

        reactor.core.publisher.Mono<Void> mono = filter.filter(exchange, chain);
        mono.block();

        verify(chain).filter(exchange);
    }

    private void stubChannelData() {
        GetChannelDataVo channel = new GetChannelDataVo();
        channel.setCode("2");
        channel.setTokenSecret(SECRET);
        when(channelDataService.getChannelDataByCode("2")).thenReturn(channel);
    }

    /**
     * 用真实的 {@link MockServerHttpRequest} 而不是 Mockito mock：ServerHttpRequest 的
     * getHeaders()/getQueryParams() 在真实实现里恒返回空集合而非 null，
     * mock 出来的 null 会把「代码是否该判空」这个判断带偏。
     */
    private ServerWebExchange mockExchange(String path, HttpHeaders headers) {
        return MockServerWebExchange.from(MockServerHttpRequest.get(path).headers(headers).build());
    }
}
