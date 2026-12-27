package com.ticketflow.gateway.filter;

import com.ticketflow.constant.Constant;
import com.ticketflow.enums.BaseCode;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import com.ticketflow.security.AdmissionPassSigner;
import com.ticketflow.util.StringUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;

/**
 * 网关无状态准入通行证过滤器（order=-1，紧随身份校验之后）。
 * 开启排队室时，下单接口未持有效 X-Admission-Pass 直接拦截，零 Redis 访问。
 */
@Slf4j
@Component
public class AdmissionPassFilter implements GlobalFilter, Ordered {

    private final AdmissionPassSigner admissionPassSigner;

    @Autowired(required = false)
    private MeterRegistry meterRegistry;

    @Value("${ticketflow.waiting-room.enabled:false}")
    private boolean waitingRoomEnabled = false;

    public AdmissionPassFilter(AdmissionPassSigner admissionPassSigner) {
        this.admissionPassSigner = admissionPassSigner;
    }

    /**
     * 排队室开启时校验下单请求的 {@code X-Admission-Pass}：无有效通行证直接返回
     * {@code WAITING_ROOM_REQUIRED}，不进入下游。
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (!waitingRoomEnabled || !isOrderCreate(exchange.getRequest().getPath().value())) {
            return chain.filter(exchange);
        }
        ServerHttpRequest request = exchange.getRequest();
        String userId = request.getHeaders().getFirst(Constant.USER_ID);
        String token = request.getHeaders().getFirst(AdmissionPassSigner.HEADER);
        String programIdParam = request.getQueryParams().getFirst("programId");
        Long expectedProgramId = null;
        if (StringUtil.isNotEmpty(programIdParam)) {
            try {
                expectedProgramId = Long.parseLong(programIdParam);
            } catch (NumberFormatException ignored) {
                expectedProgramId = null;
            }
        }
        var claims = admissionPassSigner.verify(token, userId, expectedProgramId);
        if (claims.isPresent()) {
            return chain.filter(exchange);
        }
        log.debug("网关拦截未持有效准入通行证的下单请求 path={}", request.getPath().value());
        recordPassRejected();
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        byte[] body = ("{\"code\":" + BaseCode.WAITING_ROOM_REQUIRED.getCode()
                + ",\"message\":\"" + BaseCode.WAITING_ROOM_REQUIRED.getMsg() + "\",\"data\":null}")
                .getBytes(StandardCharsets.UTF_8);
        DataBuffer buffer = exchange.getResponse().bufferFactory().wrap(body);
        return exchange.getResponse().writeWith(Mono.just(buffer));
    }

    private void recordPassRejected() {
        if (meterRegistry == null) {
            return;
        }
        try {
            meterRegistry.counter("ticketflow_waiting_room_total", "result", "pass_rejected").increment();
        } catch (RuntimeException ignored) {
            // 埋点失败不影响拦截语义
        }
    }

    private boolean isOrderCreate(String path) {
        if (StringUtil.isEmpty(path)) {
            return false;
        }
        // 先归一化再匹配，避免编码/路径穿越绕过通行证校验
        String downstream = InternalAccessFilter.toDownstreamPath(InternalAccessFilter.canonicalize(path));
        return downstream != null && (downstream.equals("/program/order/create/v2")
                || downstream.startsWith("/program/order/create/v2/"));
    }

    /**
     * 过滤器顺序：-1，位于身份校验（-2）之后、路由转发之前。
     */
    @Override
    public int getOrder() {
        return -1;
    }
}
