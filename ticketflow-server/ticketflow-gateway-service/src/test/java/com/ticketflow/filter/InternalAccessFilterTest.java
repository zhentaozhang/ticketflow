package com.ticketflow.filter;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.util.concurrent.atomic.AtomicReference;

import static com.ticketflow.constant.Constant.INTERNAL_TOKEN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * InternalAccessFilter 用例：外部请求不得触达内部接口，且转发给下游的请求必须带服务端令牌。
 */
class InternalAccessFilterTest {

    private static final String TOKEN = "unit-test-internal-token";

    @Test
    void blockInternalPathsWith404() {
        InternalAccessFilter filter = new InternalAccessFilter(TOKEN);
        String[] blocked = {
                "/ticketflow/program/program/interior/reduce/remain/number",
                "/ticketflow/program/program/record/task/update",
                "/ticketflow/basedata/channel/data/getByCode",
                "/ticketflow/customize/message/record/select",
                // 消费/生产记录写接口同样是对账证据链的写入口：匿名改「消费成功」= 伪造对账结果
                "/ticketflow/customize/message/consumer/record/update",
                "/ticketflow/customize/message/consumer/record/insert",
                "/ticketflow/customize/message/producer/record/update",
                // 订单对账是运维接口：匿名调用会把数据库当压测靶子，不该由公网触达
                "/ticketflow/order/order/reconciliation/task",
                "/actuator/env",
                "/actuator/heapdump"
        };
        for (String path : blocked) {
            AtomicReference<ServerWebExchange> passed = new AtomicReference<>();
            // 用 URI.create 构造，避免 MockServerHttpRequest(String) 内部 .encode() 把 % 再编码一次，
            // 让 fixture 与真实容器（容器只解码一次）保持一致
            MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.method(HttpMethod.POST, URI.create(path)).build());

            filter.filter(exchange, capture(passed)).block();

            assertEquals(HttpStatus.NOT_FOUND, exchange.getResponse().getStatusCode(), path);
            assertNull(passed.get(), path + " 不得进入路由链");
        }
    }

    /**
     * 回归用例：编码、重复斜杠、点段、路径参数等写法必须同样被拦截。
     * 否则下游 StripPrefix 与容器解码后仍会命中内部接口（网关注入的内部令牌会让下游放行）。
     */
    @Test
    void blockInternalPathsWrittenInAmbiguousForms() {
        InternalAccessFilter filter = new InternalAccessFilter(TOKEN);
        String[] blocked = {
                "/ticketflow/program//program/interior/reduce/remain/number",
                "/ticketflow//program/program/interior/x",
                "/ticketflow/program/%70rogram/interior/x",
                "/ticketflow/program/%2570rogram/interior/x",
                "/ticketflow/program/./program/interior/x",
                "/ticketflow/program/program/../program/interior/x",
                "/ticketflow/program/program/interior/x;jsessionid=abc",
                "/ticketflow/basedata/channel//data/getByCode",
                "/actuator//env",
                "/actuator/%65nv"
        };
        for (String path : blocked) {
            AtomicReference<ServerWebExchange> passed = new AtomicReference<>();
            // 用 URI.create 构造，避免 MockServerHttpRequest(String) 内部 .encode() 把 % 再编码一次，
            // 让 fixture 与真实容器（容器只解码一次）保持一致
            MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.method(HttpMethod.POST, URI.create(path)).build());

            filter.filter(exchange, capture(passed)).block();

            assertEquals(HttpStatus.NOT_FOUND, exchange.getResponse().getStatusCode(), path);
            assertNull(passed.get(), path + " 不得进入路由链");
        }
    }

    @Test
    void canonicalizeShouldNormalizeAmbiguousPath() {
        assertEquals("/ticketflow/program/program/interior/x",
                InternalAccessFilter.canonicalize("/ticketflow/program//program/interior/x"));
        assertEquals("/ticketflow/program/program/interior/x",
                InternalAccessFilter.canonicalize("/ticketflow/program/%70rogram/interior/x"));
        assertEquals("/ticketflow/user/user/user/update",
                InternalAccessFilter.canonicalize("/ticketflow//user/./user/update/../user/update"));
        assertEquals("/ticketflow/program/program/interior/x",
                InternalAccessFilter.canonicalize("/ticketflow/program/%2570rogram/interior/x"));
        assertEquals("/ticketflow/user/user/update",
                InternalAccessFilter.canonicalize("/ticketflow/user/user/update;jsessionid=1"));
        assertEquals("/ticketflow/user/a+b",
                InternalAccessFilter.canonicalize("/ticketflow/user/a+b"));
    }

    @Test
    void allowBusinessPathAndOverrideForgedToken() {
        InternalAccessFilter filter = new InternalAccessFilter(TOKEN);
        AtomicReference<ServerWebExchange> passed = new AtomicReference<>();
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .post("/ticketflow/user/user/update")
                .header(INTERNAL_TOKEN, "forged")
                .build());

        filter.filter(exchange, capture(passed)).block();

        assertTrue(passed.get() != null, "普通业务路径必须继续路由");
        assertEquals(TOKEN, passed.get().getRequest().getHeaders().getFirst(INTERNAL_TOKEN),
                "客户端伪造的令牌必须被服务端令牌覆盖");
    }

    @Test
    void allowActuatorHealthAndPrometheus() {
        InternalAccessFilter filter = new InternalAccessFilter(TOKEN);
        for (String path : new String[]{"/actuator/health", "/actuator/health/readiness", "/actuator/prometheus"}) {
            AtomicReference<ServerWebExchange> passed = new AtomicReference<>();
            MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get(path).build());

            filter.filter(exchange, capture(passed)).block();

            assertTrue(passed.get() != null, path + " 必须放行以便探活/抓取");
        }
    }

    @Test
    void blankServerTokenFailsFastAtStartup() {
        // 令牌为空时网关仍能启动、探活也通过，但下游 InternalTokenFilter 是 fail-closed 的，
        // 表现成「网关健康、业务全 403」。这里必须把运行期故障提前成启动期失败。
        assertThrows(IllegalStateException.class, () -> new InternalAccessFilter(""));
        assertThrows(IllegalStateException.class, () -> new InternalAccessFilter("REPLACE_ME"));
    }

    @Test
    void forgedTokenIsReplacedByServerToken() {
        InternalAccessFilter filter = new InternalAccessFilter(TOKEN);
        AtomicReference<ServerWebExchange> passed = new AtomicReference<>();
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .post("/ticketflow/user/user/update")
                .header(INTERNAL_TOKEN, "forged")
                .build());

        filter.filter(exchange, capture(passed)).block();

        assertTrue(passed.get() != null);
        assertEquals(TOKEN, passed.get().getRequest().getHeaders().getFirst(INTERNAL_TOKEN),
                "客户端伪造的内部令牌必须被服务端权威值覆盖");
    }

    @Test
    void toDownstreamPathStripsServicePrefix() {
        assertEquals("/program/interior/x",
                InternalAccessFilter.toDownstreamPath("/ticketflow/program/program/interior/x"));
        assertEquals("/user/update",
                InternalAccessFilter.toDownstreamPath("/ticketflow/user/user/update"));
        assertEquals("/program/interior/x",
                InternalAccessFilter.toDownstreamPath("/program/interior/x"));
        assertFalse(InternalAccessFilter.toDownstreamPath("/ticketflow/program/program/interior/x")
                .startsWith("/program/program"));
    }

    private WebFilterChain capture(AtomicReference<ServerWebExchange> passed) {
        return exchange -> {
            passed.set(exchange);
            return Mono.empty();
        };
    }
}