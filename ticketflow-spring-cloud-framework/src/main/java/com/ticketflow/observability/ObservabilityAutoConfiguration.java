package com.ticketflow.observability;

import com.ticketflow.base.ThreadPoolFactory;
import com.ticketflow.core.DeadLetterListener;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.InitializingBean;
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

    /**
     * 把"启动期就建好的静态线程池"补上指标。
     * <p>
     * 静态池（业务池、对账记录池）在类加载期创建，那时还没有 MeterRegistry，
     * 于是它们从来没有指标 —— 而这恰恰是负载最高、最需要观察的两个池。
     * 这里在容器启动后补注册一次（幂等）。
     */
    @Bean
    public ThreadPoolMetricsBinder threadPoolMetricsBinder(MeterRegistry meterRegistry) {
        return new ThreadPoolMetricsBinder(meterRegistry);
    }

    /**
     * 触发点：容器初始化完成后把 PENDING 的池挂到 registry 上。
     */
    public static class ThreadPoolMetricsBinder implements InitializingBean {

        private final MeterRegistry meterRegistry;

        public ThreadPoolMetricsBinder(MeterRegistry meterRegistry) {
            this.meterRegistry = meterRegistry;
        }

        @Override
        public void afterPropertiesSet() {
            ThreadPoolFactory.attachDefaultRegistry(meterRegistry);
        }
    }
}