package com.ticketflow.composite;

import org.springframework.context.annotation.Bean;

/**
 * 组合模式初始化执行器配置。
 * 将 CompositeContainer 注册为 Spring Bean，自动注入所有 AbstractComposite 实现，
 * 按 tier/order 排序后线性执行。
 */
public class CompositeAutoConfiguration {

    @Bean
    public CompositeContainer compositeContainer() {
        return new CompositeContainer();
    }

    @Bean
    public CompositeInit compositeInit(CompositeContainer compositeContainer) {
        return new CompositeInit(compositeContainer);
    }
}