package com.ticketflow.feign;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;


/**
 * Feign 扩展插件自动配置。
 * 注册 FeignRequestInterceptor，在服务间调用时传播 code 等请求上下文参数，并携带内部令牌（internalToken）。
 */

@ConditionalOnClass(name = "feign.RequestInterceptor")
public class ExtraFeignAutoConfiguration {

    @Value("${ticketflow.internal.token:}")
    public String internalToken;

    @Bean
    public FeignRequestInterceptor feignRequestInterceptor() {
        return new FeignRequestInterceptor(internalToken);
    }
}