package com.ticketflow.gateway.ratelimit;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 限流器配置。组装 RateLimiterProperty 和 RateLimiter Bean，提供API限流能力。
 */
@Configuration
public class RateLimiterConfig {
    
    @Bean
    public RateLimiterProperty rateLimiterProperty(){
        return new RateLimiterProperty();
    }
    
    @Bean
    public RateLimiter rateLimiter(RateLimiterProperty rateLimiterProperty,
                                   ObjectProvider<MeterRegistry> meterRegistryProvider){
        return new RateLimiter(rateLimiterProperty.getRatePermits(), meterRegistryProvider.getIfAvailable());
    }
}
