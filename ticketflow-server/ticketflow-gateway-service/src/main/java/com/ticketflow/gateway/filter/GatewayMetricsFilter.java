package com.ticketflow.gateway.filter;

import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 网关请求观测过滤器（order=HIGHEST_PRECEDENCE+1，紧跟 TraceIdFilter）。
 * <p>
 * 埋两个指标，专为 HPA 自定义指标（custom.metrics.k8s.io）扩缩容提供依据：
 * <ul>
 *   <li>{@code ticketflow_gateway_inflight_requests}：当前在途请求数（Gauge）。WebFlux 事件循环
 *       在 Redis 超时/下游排队时 CPU 往往不高，纯 CPU HPA 感知不到，在途请求数能直接反映"请求堆积"。</li>
 *   <li>{@code ticketflow_gateway_request_duration_seconds}：请求总耗时（Timer，含下游转发），
 *       p99 可从 histogram 计算，用于"延迟劣化即扩容"。</li>
 * </ul>
 * 注意：method 是有限基数标签（GET/POST/PUT/DELETE…），不引入 path 等无界标签，
 * 避免撑爆 Prometheus 时间线。
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class GatewayMetricsFilter implements WebFilter {

    private static final String INFLIGHT_GAUGE = "ticketflow_gateway_inflight_requests";
    private static final String DURATION_TIMER = "ticketflow_gateway_request_duration_seconds";

    private final AtomicInteger inflightRequests = new AtomicInteger();

    /**
     * 响应状态标签：取响应已设置的 HTTP 状态；业务异常同样是 200，
     * 但至少能把"传输层失败/未设状态"与"正常返回"分开。
     */
    private static String resolveStatus(ServerWebExchange exchange) {
        HttpStatusCode statusCode = exchange.getResponse().getStatusCode();
        if (statusCode == null) {
            return "none";
        }
        return String.valueOf(statusCode.value());
    }
    private final MeterRegistry meterRegistry;

    public GatewayMetricsFilter(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        meterRegistry.gauge(INFLIGHT_GAUGE, inflightRequests);
    }

    /**
     * 记录在途请求数与请求耗时（method/status 有限标签），供 HPA 与 SLO 使用。
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        inflightRequests.incrementAndGet();
        long start = System.nanoTime();
        // ServerHttpRequest#getMethod 在 Spring 6 的契约里恒非 null（未指定方法时按 GET 处理），
        // 这里不再做兜底分支：真的拿到 null 说明上游构造了非法 exchange，静默记成 UNKNOWN 反而掩盖问题。
        String method = exchange.getRequest().getMethod().name();
        return chain.filter(exchange)
                .doFinally(signal -> {
                    inflightRequests.decrementAndGet();
                    // status 也是有限标签：513/401 这类业务拒绝若只按 HTTP 200 上报，在 Prometheus 里会被当成成功，
                    // HPA 与 SLO 都看不到拒绝率。网关把业务异常压成 200，只能靠这里补出可区分的维度。
                    String status = resolveStatus(exchange);
                    meterRegistry.timer(DURATION_TIMER, "method", method, "status", status)
                            .record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
                });
    }
}
