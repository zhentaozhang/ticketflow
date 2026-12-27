package com.ticketflow.feign;

import feign.RequestTemplate;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Collection;

import static com.ticketflow.constant.Constant.CODE;
import static com.ticketflow.constant.Constant.INTERNAL_TOKEN;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Feign 请求拦截器测试：无请求上下文时跳过、转发渠道 code、非 Servlet 上下文吞异常、始终携带内部令牌。
 */
class FeignRequestInterceptorTest {

    @AfterEach
    void tearDown() {
        RequestContextHolder.setRequestAttributes(null);
    }

    @Test
    void applyShouldSkipWhenNoRequestAttributes() {
        FeignRequestInterceptor interceptor = new FeignRequestInterceptor("");
        RequestTemplate template = new RequestTemplate();

        assertDoesNotThrow(() -> interceptor.apply(template));
        assertTrue(template.headers().isEmpty());
    }

    @Test
    void applyShouldPropagateCodeFromRequest() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getHeader(CODE)).thenReturn("2");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        FeignRequestInterceptor interceptor = new FeignRequestInterceptor("");
        RequestTemplate template = new RequestTemplate();

        interceptor.apply(template);

        assertEquals("2", headerValue(template, CODE));
    }

    @Test
    void applyShouldSwallowExceptionWhenAttributesNotServlet() {
        RequestContextHolder.setRequestAttributes(mock(RequestAttributes.class));
        FeignRequestInterceptor interceptor = new FeignRequestInterceptor("");
        RequestTemplate template = new RequestTemplate();

        assertDoesNotThrow(() -> interceptor.apply(template));
        assertTrue(template.headers().isEmpty());
    }

    @Test
    void applyShouldCarryInternalTokenEvenWithoutRequestAttributes() {
        // 定时任务/异步线程没有 RequestContextHolder，但服务间调用依然必须带内部令牌
        FeignRequestInterceptor interceptor = new FeignRequestInterceptor("unit-token");
        RequestTemplate template = new RequestTemplate();

        interceptor.apply(template);

        assertEquals("unit-token", headerValue(template, INTERNAL_TOKEN));
    }

    @Test
    void applyShouldSkipInternalTokenWhenNotConfigured() {
        FeignRequestInterceptor interceptor = new FeignRequestInterceptor("");
        RequestTemplate template = new RequestTemplate();

        interceptor.apply(template);

        assertNull(headerValue(template, INTERNAL_TOKEN));
    }


    private String headerValue(RequestTemplate template, String name) {
        Collection<String> values = template.headers().get(name);
        if (values == null || values.isEmpty()) {
            return null;
        }
        return values.iterator().next();
    }
}