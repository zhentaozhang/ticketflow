package com.ticketflow.gateway.filter;

import com.ticketflow.trace.TraceContextUtil;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * TraceId 过滤器测试：缺失时生成并写响应头、复用已有 X-Trace-Id、从 traceparent 提取、非法值覆盖为合规值。
 */
class TraceIdFilterTest {

    private final TraceIdFilter filter = new TraceIdFilter();

    @Test
    void shouldGenerateTraceIdAndAddResponseHeaderWhenMissing() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/ticketflow/program/program/detail").build()
        );

        AtomicReference<ServerWebExchange> captured = new AtomicReference<>();
        WebFilterChain chain = mutated -> {
            captured.set(mutated);
            return Mono.empty();
        };

        filter.filter(exchange, chain).block();

        // 验证请求已被修改，注入了 traceparent 与 X-Trace-Id
        ServerWebExchange mutatedExchange = captured.get();
        assertNotNull(mutatedExchange);
        String requestTraceId = mutatedExchange.getRequest().getHeaders().getFirst(TraceContextUtil.X_TRACE_ID);
        String traceparent = mutatedExchange.getRequest().getHeaders().getFirst(TraceContextUtil.TRACEPARENT);

        assertNotNull(requestTraceId);
        assertEquals(32, requestTraceId.length());
        assertNotNull(traceparent);
        assertTrue(traceparent.contains(requestTraceId));

        // 触发 beforeCommit 提交响应头
        exchange.getResponse().setComplete().block();
        assertEquals(requestTraceId, exchange.getResponse().getHeaders().getFirst(TraceContextUtil.X_TRACE_ID));
    }

    @Test
    void shouldUseExistingXTraceId() {
        String existingTraceId = "4bf92f3577b34da6a3ce929d0e0e4736";
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/ticketflow/order/order/create")
                        .header(TraceContextUtil.X_TRACE_ID, existingTraceId)
                        .build()
        );

        AtomicReference<ServerWebExchange> captured = new AtomicReference<>();
        WebFilterChain chain = mutated -> {
            captured.set(mutated);
            return Mono.empty();
        };

        filter.filter(exchange, chain).block();

        ServerWebExchange mutatedExchange = captured.get();
        assertNotNull(mutatedExchange);
        assertEquals(existingTraceId, mutatedExchange.getRequest().getHeaders().getFirst(TraceContextUtil.X_TRACE_ID));

        exchange.getResponse().setComplete().block();
        assertEquals(existingTraceId, exchange.getResponse().getHeaders().getFirst(TraceContextUtil.X_TRACE_ID));
    }

    @Test
    void shouldExtractTraceIdFromTraceparent() {
        String existingTraceId = "0af7651916cd43dd8448eb211c80319c";
        String traceparent = "00-" + existingTraceId + "-b7ad6b7169203331-01";

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/ticketflow/order/order/create")
                        .header(TraceContextUtil.TRACEPARENT, traceparent)
                        .build()
        );

        AtomicReference<ServerWebExchange> captured = new AtomicReference<>();
        WebFilterChain chain = mutated -> {
            captured.set(mutated);
            return Mono.empty();
        };

        filter.filter(exchange, chain).block();

        ServerWebExchange mutatedExchange = captured.get();
        assertNotNull(mutatedExchange);
        assertEquals(existingTraceId, mutatedExchange.getRequest().getHeaders().getFirst(TraceContextUtil.X_TRACE_ID));

        exchange.getResponse().setComplete().block();
        assertEquals(existingTraceId, exchange.getResponse().getHeaders().getFirst(TraceContextUtil.X_TRACE_ID));
    }

    @Test
    void shouldDiscardInvalidXTraceIdAndGenerateValidHexTraceId() {
        String invalidXTraceId = "abc";
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/ticketflow/order/order/create")
                        .header(TraceContextUtil.X_TRACE_ID, invalidXTraceId)
                        .build()
        );

        AtomicReference<ServerWebExchange> captured = new AtomicReference<>();
        WebFilterChain chain = mutated -> {
            captured.set(mutated);
            return Mono.empty();
        };

        filter.filter(exchange, chain).block();

        ServerWebExchange mutatedExchange = captured.get();
        assertNotNull(mutatedExchange);
        String requestTraceId = mutatedExchange.getRequest().getHeaders().getFirst(TraceContextUtil.X_TRACE_ID);
        String traceparent = mutatedExchange.getRequest().getHeaders().getFirst(TraceContextUtil.TRACEPARENT);

        assertNotNull(requestTraceId);
        assertNotEquals(invalidXTraceId, requestTraceId);
        assertTrue(TraceContextUtil.isValidTraceId(requestTraceId));

        assertNotNull(traceparent);
        assertTrue(traceparent.contains(requestTraceId));

        exchange.getResponse().setComplete().block();
        assertEquals(requestTraceId, exchange.getResponse().getHeaders().getFirst(TraceContextUtil.X_TRACE_ID));
    }

    @Test
    void shouldOverwriteInvalidTraceparentWithValidHeader() {
        String invalidTraceparent = "00-invalid-span-01";
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/ticketflow/order/order/create")
                        .header(TraceContextUtil.TRACEPARENT, invalidTraceparent)
                        .build()
        );

        AtomicReference<ServerWebExchange> captured = new AtomicReference<>();
        WebFilterChain chain = mutated -> {
            captured.set(mutated);
            return Mono.empty();
        };

        filter.filter(exchange, chain).block();

        ServerWebExchange mutatedExchange = captured.get();
        assertNotNull(mutatedExchange);
        String requestTraceId = mutatedExchange.getRequest().getHeaders().getFirst(TraceContextUtil.X_TRACE_ID);
        String traceparent = mutatedExchange.getRequest().getHeaders().getFirst(TraceContextUtil.TRACEPARENT);

        assertNotNull(requestTraceId);
        assertTrue(TraceContextUtil.isValidTraceId(requestTraceId));

        assertNotNull(traceparent);
        assertNotEquals(invalidTraceparent, traceparent);
        assertTrue(traceparent.contains(requestTraceId));
        assertEquals(requestTraceId, TraceContextUtil.extractTraceId(traceparent));

        exchange.getResponse().setComplete().block();
        assertEquals(requestTraceId, exchange.getResponse().getHeaders().getFirst(TraceContextUtil.X_TRACE_ID));
    }
}
