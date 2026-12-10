package com.ticketflow.filter;

import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.ratelimit.RateLimiterProperty;
import com.ticketflow.ratelimit.RouteRateLimitProperties;
import com.ticketflow.redis.RedisCache;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DistributedRateLimitFilterTest {

    @Mock
    private RedisCache redisCache;

    @Mock
    private GatewayFilterChain chain;

    private MeterRegistry meterRegistry;
    private RateLimiterProperty property;
    private RouteRateLimitProperties routeProperties;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        property = new RateLimiterProperty();
        property.setDistributedEnabled(true);
        property.setDistributedQps(100);
        property.setDistributedBurst(200);
        property.setDistributedKey("ticketflow:gateway:test-rate-limit");
        routeProperties = new RouteRateLimitProperties();
    }

    private DistributedRateLimitFilter createFilter() {
        return new DistributedRateLimitFilter(redisCache, property, routeProperties, meterRegistry);
    }

    @Test
    @SuppressWarnings("unchecked")
    void testRequestAllowed() {
        DistributedRateLimitFilter filter = createFilter();
        when(redisCache.executeScript(any(RedisScript.class), anyList(), any(), any(), any(), any()))
                .thenReturn(1L);
        when(chain.filter(any(ServerWebExchange.class))).thenReturn(Mono.empty());

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/ticketflow/program/detail").build());

        StepVerifier.create(filter.filter(exchange, chain))
                .verifyComplete();

        verify(chain).filter(exchange);
        assertEquals(1.0, meterRegistry.get("ticketflow_gateway_distributed_rate_limit_total")
                .tag("result", "allowed").counter().count());
    }

    @Test
    @SuppressWarnings("unchecked")
    void testRequestRejected() {
        DistributedRateLimitFilter filter = createFilter();
        when(redisCache.executeScript(any(RedisScript.class), anyList(), any(), any(), any(), any()))
                .thenReturn(0L);

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/ticketflow/order/create").build());

        StepVerifier.create(filter.filter(exchange, chain))
                .expectErrorMatches(throwable -> throwable instanceof TicketFlowFrameException
                        && ((TicketFlowFrameException) throwable).getCode()
                        == BaseCode.OPERATION_IS_TOO_FREQUENT_PLEASE_TRY_AGAIN_LATER.getCode())
                .verify();

        verify(chain, never()).filter(any(ServerWebExchange.class));
        assertEquals(1.0, meterRegistry.get("ticketflow_gateway_distributed_rate_limit_total")
                .tag("result", "rejected").counter().count());
    }

    @Test
    @SuppressWarnings("unchecked")
    void testFailOpenOnRedisException() {
        DistributedRateLimitFilter filter = createFilter();
        when(redisCache.executeScript(any(RedisScript.class), anyList(), any(), any(), any(), any()))
                .thenThrow(new RedisConnectionFailureException("Redis connection timed out"));
        when(chain.filter(any(ServerWebExchange.class))).thenReturn(Mono.empty());

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/ticketflow/order/order/create").build());

        StepVerifier.create(filter.filter(exchange, chain))
                .verifyComplete();

        verify(chain).filter(exchange);
        assertEquals(1.0, meterRegistry.get("ticketflow_gateway_distributed_rate_limit_total")
                .tag("result", "fallback").counter().count());
    }

    @Test
    @SuppressWarnings("unchecked")
    void testFailOpenOnInvalidScriptResult() {
        DistributedRateLimitFilter filter = createFilter();
        when(redisCache.executeScript(any(RedisScript.class), anyList(), any(), any(), any(), any()))
                .thenReturn(-1L);
        when(chain.filter(any(ServerWebExchange.class))).thenReturn(Mono.empty());

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/ticketflow/user/info").build());

        StepVerifier.create(filter.filter(exchange, chain))
                .verifyComplete();

        verify(chain).filter(exchange);
        assertEquals(1.0, meterRegistry.get("ticketflow_gateway_distributed_rate_limit_total")
                .tag("result", "fallback").counter().count());
    }

    @Test
    @SuppressWarnings("unchecked")
    void testFailOpenOnNonNumberResult() {
        DistributedRateLimitFilter filter = createFilter();
        when(redisCache.executeScript(any(RedisScript.class), anyList(), any(), any(), any(), any()))
                .thenReturn("unexpected");
        when(chain.filter(any(ServerWebExchange.class))).thenReturn(Mono.empty());

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/ticketflow/user/info").build());

        StepVerifier.create(filter.filter(exchange, chain))
                .verifyComplete();

        verify(chain).filter(exchange);
        assertEquals(1.0, meterRegistry.get("ticketflow_gateway_distributed_rate_limit_total")
                .tag("result", "fallback").counter().count());
    }

    @Test
    void testBypassActuatorEndpoints() {
        DistributedRateLimitFilter filter = createFilter();
        AtomicBoolean chainExecuted = new AtomicBoolean(false);
        GatewayFilterChain dummyChain = ex -> {
            chainExecuted.set(true);
            return Mono.empty();
        };

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/actuator/prometheus").build());

        StepVerifier.create(filter.filter(exchange, dummyChain))
                .verifyComplete();

        assertTrue(chainExecuted.get());
        verify(redisCache, never()).executeScript(any(RedisScript.class), anyList(), any(), any(), any(), any());
    }

    @Test
    void testIllegalQpsThrowsException() {
        property.setDistributedQps(0);
        assertThrows(IllegalStateException.class, () ->
                new DistributedRateLimitFilter(redisCache, property, routeProperties, meterRegistry));

        property.setDistributedQps(-10);
        assertThrows(IllegalStateException.class, () ->
                new DistributedRateLimitFilter(redisCache, property, routeProperties, meterRegistry));
    }

    @Test
    void testBurstCapacityFloorAtQps() {
        property.setDistributedQps(500);
        property.setDistributedBurst(100); // burst < qps
        property.setDistributedKey("   "); // blank key fallback

        DistributedRateLimitFilter filter = createFilter();
        assertEquals(-3, filter.getOrder());
    }

    @Test
    @SuppressWarnings("unchecked")
    void routeLimitUsesLongestPrefixAndConsumesGlobalAndRouteBuckets() {
        RouteRateLimitProperties.RouteLimit orderLimit = new RouteRateLimitProperties.RouteLimit();
        orderLimit.setPrefix("/ticketflow/order/");
        orderLimit.setQps(20);
        orderLimit.setBurst(40);
        RouteRateLimitProperties.RouteLimit ticketVerifyLimit = new RouteRateLimitProperties.RouteLimit();
        ticketVerifyLimit.setPrefix("/ticketflow/order/ticket/verify");
        ticketVerifyLimit.setQps(5);
        ticketVerifyLimit.setBurst(10);
        routeProperties.setLimits(List.of(orderLimit, ticketVerifyLimit));

        when(redisCache.executeScript(any(RedisScript.class), anyList(), any(), any(), any(), any()))
                .thenReturn(1L, 1L);
        when(chain.filter(any(ServerWebExchange.class))).thenReturn(Mono.empty());
        DistributedRateLimitFilter filter = createFilter();

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/ticketflow/order/ticket/verify").build());

        StepVerifier.create(filter.filter(exchange, chain))
                .verifyComplete();

        verify(redisCache, org.mockito.Mockito.times(2))
                .executeScript(any(RedisScript.class), anyList(), any(), any(), any(), any());
        org.mockito.ArgumentCaptor<List<String>> keysCaptor =
                org.mockito.ArgumentCaptor.forClass(List.class);
        verify(redisCache, org.mockito.Mockito.times(2))
                .executeScript(any(RedisScript.class), keysCaptor.capture(),
                        any(), any(), any(), any());
        assertTrue(keysCaptor.getAllValues().get(1).get(0).endsWith(
                ":route:/ticketflow/order/ticket/verify"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void routeLimitRejectsEvenWhenGlobalBucketAllows() {
        RouteRateLimitProperties.RouteLimit orderLimit = new RouteRateLimitProperties.RouteLimit();
        orderLimit.setPrefix("/ticketflow/order/");
        orderLimit.setQps(20);
        orderLimit.setBurst(40);
        routeProperties.setLimits(List.of(orderLimit));
        when(redisCache.executeScript(any(RedisScript.class), anyList(), any(), any(), any(), any()))
                .thenReturn(1L, 0L);
        DistributedRateLimitFilter filter = createFilter();

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/ticketflow/order/order/pay").build());

        StepVerifier.create(filter.filter(exchange, chain))
                .expectErrorMatches(throwable -> throwable instanceof TicketFlowFrameException
                        && ((TicketFlowFrameException) throwable).getCode()
                        == BaseCode.OPERATION_IS_TOO_FREQUENT_PLEASE_TRY_AGAIN_LATER.getCode())
                .verify();

        verify(chain, never()).filter(any(ServerWebExchange.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void unmatchedRouteKeepsSingleGlobalBucketCall() {
        RouteRateLimitProperties.RouteLimit orderLimit = new RouteRateLimitProperties.RouteLimit();
        orderLimit.setPrefix("/ticketflow/order/");
        orderLimit.setQps(20);
        routeProperties.setLimits(List.of(orderLimit));
        when(redisCache.executeScript(any(RedisScript.class), anyList(), any(), any(), any(), any()))
                .thenReturn(1L);
        when(chain.filter(any(ServerWebExchange.class))).thenReturn(Mono.empty());
        DistributedRateLimitFilter filter = createFilter();

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/ticketflow/program/detail").build());

        StepVerifier.create(filter.filter(exchange, chain))
                .verifyComplete();

        verify(redisCache).executeScript(any(RedisScript.class), anyList(), any(), any(), any(), any());
    }

    @Test
    void invalidRouteQpsFailsFast() {
        RouteRateLimitProperties.RouteLimit orderLimit = new RouteRateLimitProperties.RouteLimit();
        orderLimit.setPrefix("/ticketflow/order/");
        orderLimit.setQps(0);
        routeProperties.setLimits(List.of(orderLimit));

        assertThrows(IllegalStateException.class, this::createFilter);
    }
}
