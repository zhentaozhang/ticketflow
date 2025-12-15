package com.ticketflow.config;

import com.ticketflow.conf.FeignConfig;
import com.ticketflow.constant.Constant;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 网关自身 Feign 调用的 internalToken 透传回归。
 */
class GatewayFeignInternalTokenTest {

    @Test
    @DisplayName("配置了 internalToken 时，Feign 请求必须带 internalToken 头")
    void addsInternalTokenHeader() {
        RequestInterceptor interceptor = new FeignConfig().internalTokenRequestInterceptor("secret-token");
        RequestTemplate template = new RequestTemplate();

        interceptor.apply(template);

        assertEquals("secret-token", template.headers().get(Constant.INTERNAL_TOKEN).iterator().next());
    }

    @Test
    @DisplayName("internalToken 为空时不写空头")
    void skipsBlankInternalToken() {
        RequestInterceptor interceptor = new FeignConfig().internalTokenRequestInterceptor(" ");
        RequestTemplate template = new RequestTemplate();

        interceptor.apply(template);

        assertNull(template.headers().get(Constant.INTERNAL_TOKEN));
    }
}