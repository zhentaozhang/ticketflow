package com.ticketflow.gateway.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketflow.threadpool.ThreadPoolFactory;
import com.ticketflow.constant.Constant;
import feign.RequestInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.http.HttpMessageConverters;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.util.StringUtils;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * 网关作为 Feign 调用方所需的客户端配置。
 * <p>
 * 网关是 WebFlux 模块，不依赖 ticketflow-platform-framework，
 * 因此下游服务共用的 FeignRequestInterceptor / 消息转换器需要在这里各补一份最小实现。
 */
@Configuration
public class FeignConfig {

    /**
     * Feign 的 {@code SpringEncoder} 需要 {@code HttpMessageConverters}，但 Spring Boot 的
     * {@code HttpMessageConvertersAutoConfiguration} 带 {@code NotReactiveWebApplicationCondition}，
     * 在 WebFlux 应用里不会注册它。网关是 reactive 应用又要调 Feign（UserClient 是 POST + JSON body），
     * 缺了它会在第一次调用时抛 NoSuchBeanDefinitionException。
     * <p>
     * 这里只给 Feign 的请求编码用，复用容器的 ObjectMapper，保证 DTO 序列化口径与其它服务一致。
     */
    @Bean
    @ConditionalOnMissingBean
    public HttpMessageConverters httpMessageConverters(ObjectMapper objectMapper) {
        return new HttpMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper));
    }

    /**
     * 网关自己的 Feign 调用（目前是 UserClient）也需要携带 internalToken，
     * 避免 /channel/data/getSecretByCode 被 user-service 的 InternalTokenFilter 403。
     */
    @Bean
    public RequestInterceptor internalTokenRequestInterceptor(
            @Value("${ticketflow.internal.token:}") String internalToken) {
        return template -> {
            if (StringUtils.hasText(internalToken)) {
                template.header(Constant.INTERNAL_TOKEN, internalToken);
            }
        };
    }

    /**
     * Feign 是同步阻塞调用，Gateway 不能占用 Netty EventLoop 线程，
     * 所以远程调用统一提交到这个独立线程池执行。
     */
    @Bean
    public ThreadPoolExecutor threadPoolExecutor() {
        return ThreadPoolFactory.bulkhead(
                "gateway-feign",
                Runtime.getRuntime().availableProcessors(),
                Runtime.getRuntime().availableProcessors() + 10,
                256,
                new ThreadPoolExecutor.CallerRunsPolicy());
    }
}