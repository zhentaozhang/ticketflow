package com.ticketflow.gateway.filter;

import com.ticketflow.constant.Constant;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.security.AdmissionPassSigner;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 网关准入通行证过滤器测试：缺证拦截、有效通行证放行、非下单路径放行。
 */
class AdmissionPassFilterTest {

    private final AdmissionPassSigner signer = new AdmissionPassSigner("v1", "unit-test-secret");

    private AdmissionPassFilter filter(boolean enabled) {
        AdmissionPassFilter filter = new AdmissionPassFilter(signer);
        ReflectionTestUtils.setField(filter, "waitingRoomEnabled", enabled);
        return filter;
    }

    @Test
    void missingPassShouldBeRejectedWith300510() {
        AdmissionPassFilter filter = filter(true);
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .post("/ticketflow/program/program/order/create/v2")
                .header(Constant.USER_ID, "100")
                .build());
        AtomicReference<ServerWebExchange> passed = new AtomicReference<>();

        filter.filter(exchange, ex -> {
            passed.set(ex);
            return Mono.empty();
        }).block();

        assertNull(passed.get());
        String body = exchange.getResponse().getBodyAsString().block();
        assertNotNull(body);
        assertEquals(true, body.contains(String.valueOf(BaseCode.WAITING_ROOM_REQUIRED.getCode())));
    }

    @Test
    void validPassShouldPassThrough() {
        AdmissionPassFilter filter = filter(true);
        String token = signer.issue("100", 200L, 1L);
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .post("/ticketflow/program/program/order/create/v2?programId=200")
                .header(Constant.USER_ID, "100")
                .header(AdmissionPassSigner.HEADER, token)
                .build());
        AtomicReference<ServerWebExchange> passed = new AtomicReference<>();

        filter.filter(exchange, ex -> {
            passed.set(ex);
            return Mono.empty();
        }).block();

        assertNotNull(passed.get());
    }

    @Test
    void passForAnotherProgramShouldBeRejected() {
        AdmissionPassFilter filter = filter(true);
        String token = signer.issue("100", 200L, 1L);
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .post("/ticketflow/program/program/order/create/v2?programId=201")
                .header(Constant.USER_ID, "100")
                .header(AdmissionPassSigner.HEADER, token)
                .build());
        AtomicReference<ServerWebExchange> passed = new AtomicReference<>();

        filter.filter(exchange, ex -> {
            passed.set(ex);
            return Mono.empty();
        }).block();

        assertNull(passed.get());
        String body = exchange.getResponse().getBodyAsString().block();
        assertNotNull(body);
        assertEquals(true, body.contains(String.valueOf(BaseCode.WAITING_ROOM_REQUIRED.getCode())));
    }

    @Test
    void disabledOrOtherPathShouldPassThrough() {
        AdmissionPassFilter disabled = filter(false);
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .post("/ticketflow/program/program/order/create/v2")
                .header(Constant.USER_ID, "100")
                .build());
        AtomicReference<ServerWebExchange> passed = new AtomicReference<>();
        disabled.filter(exchange, ex -> {
            passed.set(ex);
            return Mono.empty();
        }).block();
        assertNotNull(passed.get());

        AdmissionPassFilter enabled = filter(true);
        MockServerWebExchange other = MockServerWebExchange.from(MockServerHttpRequest
                .post("/ticketflow/program/program/detail")
                .build());
        AtomicReference<ServerWebExchange> otherPassed = new AtomicReference<>();
        enabled.filter(other, ex -> {
            otherPassed.set(ex);
            return Mono.empty();
        }).block();
        assertNotNull(otherPassed.get());
    }
}
