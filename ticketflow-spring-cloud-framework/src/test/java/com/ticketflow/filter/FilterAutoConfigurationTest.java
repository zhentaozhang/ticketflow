package com.ticketflow.filter;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.servlet.FilterRegistrationBean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 内部令牌配置守卫用例。
 * <p>
 * 背景：k8s/base/secret.yaml 里的 INTERNAL_TOKEN 是 REPLACE_ME 占位符。如果运维忘记覆盖就发布，
 * 所有下游服务的内部鉴权会退化成「公开常量」，任何人只要知道仓库内容就能绕过网关直连服务端口。
 * 因此占位符必须在启动阶段被拒绝，而不是等到被攻击时才发现。
 */
class FilterAutoConfigurationTest {

    private final FilterAutoConfiguration configuration = new FilterAutoConfiguration();

    @Test
    @DisplayName("REPLACE_ME 占位令牌必须让启动直接失败")
    void placeholderTokenShouldFailFast() {
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> configuration.internalTokenFilter("REPLACE_ME"));
        assertTrue(ex.getMessage().contains("INTERNAL_TOKEN"));
    }

    @Test
    @DisplayName("占位符大小写与空白也要识别，避免用 replace_me 绕过")
    void placeholderTokenShouldBeCaseAndSpaceInsensitive() {
        assertThrows(IllegalStateException.class, () -> configuration.internalTokenFilter("  replace_me "));
        assertThrows(IllegalStateException.class, () -> configuration.internalTokenFilter("change_me"));
    }

    @Test
    @DisplayName("正常令牌照常注册过滤器，并且挂在最高优先级")
    void realTokenShouldRegisterFilter() {
        FilterRegistrationBean<InternalTokenFilter> bean = configuration.internalTokenFilter("s3cr3t-token-value");
        assertEquals(Integer.MIN_VALUE, bean.getOrder());
        assertTrue(bean.getUrlPatterns().contains("/*"));
    }

    @Test
    @DisplayName("compose 开发态默认令牌允许启动（仅告警），避免本地矩阵无法起服务")
    void devDefaultTokenShouldStillStart() {
        FilterRegistrationBean<InternalTokenFilter> bean =
                configuration.internalTokenFilter("ticketflow-dev-internal-token");
        assertEquals(Integer.MIN_VALUE, bean.getOrder());
    }

    @Test
    @DisplayName("空令牌保持原有 fail-closed 行为：注册过滤器，由过滤器逐请求拒绝")
    void emptyTokenShouldKeepFailClosedRegistration() {
        FilterRegistrationBean<InternalTokenFilter> bean = configuration.internalTokenFilter("");
        assertEquals(Integer.MIN_VALUE, bean.getOrder());
    }
}
