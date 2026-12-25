package com.ticketflow.gateway.config;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.web.reactive.error.ErrorWebFluxAutoConfiguration;
import org.springframework.boot.web.reactive.error.ErrorWebExceptionHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;

/**
 * 网关全局异常处理装配。
 * <p>
 * 必须排在 {@link ErrorWebFluxAutoConfiguration} 之前：两者都要注册名为
 * {@code errorWebExceptionHandler} 的 Bean，Spring Boot 3.5 默认禁止 Bean 定义覆盖，
 * 后注册的一侧会直接让应用启动失败。这里先注册自己的处理器，
 * Boot 的自动配置检测到同类型 Bean 后会自动退让。
 */
@AutoConfiguration(before = ErrorWebFluxAutoConfiguration.class)
public class GatewayAutoConfiguration {

    @Bean
    @Order(-2)
    public ErrorWebExceptionHandler errorWebExceptionHandler() {
        return new GatewayDefaultExceptionHandler();
    }
}