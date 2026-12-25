package com.ticketflow.gateway.config;

import com.ticketflow.trace.TraceContextUtil;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.config.CorsRegistry;
import org.springframework.web.reactive.config.WebFluxConfigurer;

/**
 * 网关 CORS 跨域配置。
 * <p>
 * 允许所有来源、方法、请求头，并暴露 TraceId 供前端排查链路；
 * 因携带凭证（Cookie / Authorization），这里用 allowedOriginPatterns 而不是 allowedOrigins。
 */
@Configuration
public class WebFluxConfig implements WebFluxConfigurer {

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/**")
                .allowedOriginPatterns("*")
                .allowedMethods("*")
                .allowedHeaders("*")
                .exposedHeaders(TraceContextUtil.X_TRACE_ID)
                .allowCredentials(true)
                .maxAge(3600L);
    }
}