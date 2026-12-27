package com.ticketflow.gateway.filter;

import com.ticketflow.trace.TraceContextUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * 网关全局链路追踪第一公里过滤器（WebFilter，最高优先级）。
 * <p>
 * 解决生产环境两大痛点：
 * 1. 响应头注入：确保所有对外 HTTP 响应（无论业务 200 成功、业务报错、鉴权失败还是网关熔断 429）
 *    均携带 {@code X-Trace-Id} 响应头，供前端、移动端和客服精准定位链路；
 * 2. 链路上下文透传：若请求未携带标准 W3C {@code traceparent}，网关自动生成合规 TraceId
 *    并注入下游请求，杜绝非 Agent 启动或未注入情况下的断流。
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceIdFilter implements WebFilter {

    /**
     * 解析或生成 32 位十六进制 TraceId，写入响应头并补齐/覆盖下游的
     * {@code X-Trace-Id} 与 W3C {@code traceparent}。
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String existingTraceId = resolveExistingTraceId(exchange.getRequest());
        final String finalTraceId = TraceContextUtil.isValidTraceId(existingTraceId)
                ? existingTraceId.toLowerCase()
                : TraceContextUtil.generateTraceId();

        // 无论后续执行成功或发生异常短路，响应提交前确保写入 X-Trace-Id 响应头
        exchange.getResponse().beforeCommit(() -> {
            if (!exchange.getResponse().getHeaders().containsKey(TraceContextUtil.X_TRACE_ID)) {
                exchange.getResponse().getHeaders().set(TraceContextUtil.X_TRACE_ID, finalTraceId);
            }
            return Mono.empty();
        });

        // 校验并补充/覆盖下游请求头中的 X-Trace-Id 与 traceparent
        ServerHttpRequest.Builder requestBuilder = exchange.getRequest().mutate();
        boolean mutated = false;

        String currentXTraceId = exchange.getRequest().getHeaders().getFirst(TraceContextUtil.X_TRACE_ID);
        if (!TraceContextUtil.isValidTraceId(currentXTraceId)) {
            requestBuilder.header(TraceContextUtil.X_TRACE_ID, finalTraceId);
            mutated = true;
        }

        String currentTraceparent = exchange.getRequest().getHeaders().getFirst(TraceContextUtil.TRACEPARENT);
        String extractedTraceId = TraceContextUtil.extractTraceId(currentTraceparent);
        if (extractedTraceId == null) {
            // 当前 traceparent 不存在或格式非法（无法提取合规 32 位 Hex TraceId），强制覆盖为标准合规头
            requestBuilder.header(TraceContextUtil.TRACEPARENT, TraceContextUtil.buildTraceparent(finalTraceId));
            mutated = true;
        }

        ServerWebExchange mutatedExchange = mutated
                ? exchange.mutate().request(requestBuilder.build()).build()
                : exchange;

        return chain.filter(mutatedExchange);
    }

    private String resolveExistingTraceId(ServerHttpRequest request) {
        // 1. 优先从 X-Trace-Id 提取
        String xTraceId = request.getHeaders().getFirst(TraceContextUtil.X_TRACE_ID);
        if (isValidTraceId(xTraceId)) {
            return xTraceId.toLowerCase();
        }

        // 2. 其次尝试从 W3C traceparent 提取
        String traceparent = request.getHeaders().getFirst(TraceContextUtil.TRACEPARENT);
        String extracted = TraceContextUtil.extractTraceId(traceparent);
        if (isValidTraceId(extracted)) {
            return extracted.toLowerCase();
        }

        // 3. 再次尝试获取当前活跃上下文（若接入了 OTel Agent）
        String otelTraceId = TraceContextUtil.getTraceId();
        if (isValidTraceId(otelTraceId)) {
            return otelTraceId.toLowerCase();
        }

        return null;
    }

    private boolean isValidTraceId(String traceId) {
        return TraceContextUtil.isValidTraceId(traceId);
    }
}
