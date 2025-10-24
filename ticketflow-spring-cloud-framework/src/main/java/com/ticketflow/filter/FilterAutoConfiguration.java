package com.ticketflow.filter;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;

import java.util.Locale;
import java.util.Set;

/**
 * Servlet 过滤器链自动配置。
 * 注册 InternalTokenFilter（内部令牌校验，网关之外的直连一律拒绝）、
 * RequestWrapperFilter（请求体缓存）、
 * BaseParameterFilter（业务上下文参数透传）
 *
 * 说明：链路追踪（trace_id/span_id）由 OpenTelemetry Java Agent 注入 MDC，不再注册链路 Filter。
 */
@Slf4j
public class FilterAutoConfiguration {

    /**
     * 常见占位符令牌：k8s/base/secret.yaml 里的 REPLACE_ME、脚手架模板里的 CHANGE_ME 等。
     * 这些值一旦被带进运行时，内部令牌边界等于「公开常量」——任何知道仓库内容的人都能直接
     * 打到服务端口。所以发现即启动失败，而不是打一行日志继续跑。
     */
    private static final Set<String> PLACEHOLDER_TOKENS = Set.of("REPLACE_ME", "CHANGE_ME", "TODO", "PLACEHOLDER");

    /** docker-compose 演示矩阵使用的开发态令牌：允许启动，但必须显式告警。 */
    private static final String DEV_DEFAULT_TOKEN = "ticketflow-dev-internal-token";

    /**
     * 校验内部令牌取值：占位符直接启动失败；开发态默认值告警但不阻断（compose 矩阵依赖它）。
     */
    static String validateInternalToken(final String internalToken) {
        String token = internalToken == null ? "" : internalToken.trim();
        if (PLACEHOLDER_TOKENS.contains(token.toUpperCase(Locale.ROOT))) {
            throw new IllegalStateException("ticketflow.internal.token 仍是占位值 [" + token
                    + "]，请通过环境变量 INTERNAL_TOKEN 注入真实令牌后再启动；否则下游服务等同于没有内部鉴权");
        }
        if (DEV_DEFAULT_TOKEN.equals(token)) {
            log.warn("ticketflow.internal.token 正在使用 docker-compose 开发态默认值，生产环境必须通过 INTERNAL_TOKEN 覆盖");
        }
        return token;
    }

    /**
     * 内部令牌过滤器：最先执行，保证任何业务接口被绕过网关直连时直接 403。
     * 令牌来自环境变量 INTERNAL_TOKEN（与网关 base-data 调用链共用同一套配置），未配置则 fail closed。
     */
    @Bean
    public FilterRegistrationBean<InternalTokenFilter> internalTokenFilter(
            @Value("${ticketflow.internal.token:}") String internalToken) {
        FilterRegistrationBean<InternalTokenFilter> registration =
                new FilterRegistrationBean<>(new InternalTokenFilter(validateInternalToken(internalToken)));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        registration.addUrlPatterns("/*");
        return registration;
    }

    @Bean
    public RequestWrapperFilter requestWrapperFilter() {
        return new RequestWrapperFilter();
    }

    @Bean
    public BaseParameterFilter baseParameterFilter() {
        return new BaseParameterFilter();
    }

}
