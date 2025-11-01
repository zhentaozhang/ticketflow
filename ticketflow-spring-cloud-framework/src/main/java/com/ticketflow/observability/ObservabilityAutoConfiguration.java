package com.ticketflow.observability;

import com.ticketflow.core.DeadLetterListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 可观测性公共自动配置：当类路径存在延迟队列 {@link DeadLetterListener} 时自动注册死信指标监听器。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(DeadLetterListener.class)
public class ObservabilityAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(DeadLetterListener.class)
    public DelayQueueDeadLetterMetricsListener delayQueueDeadLetterMetricsListener() {
        return new DelayQueueDeadLetterMetricsListener();
    }
}
