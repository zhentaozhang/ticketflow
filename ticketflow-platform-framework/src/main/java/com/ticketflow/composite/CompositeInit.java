package com.ticketflow.composite;

import lombok.AllArgsConstructor;
import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.context.ApplicationListener;

/**
 * CompositeContainer 初始化触发点。
 * 在应用启动完成后扫描所有 AbstractComposite Bean，按 type 分组并排序。
 */
@AllArgsConstructor
public class CompositeInit implements ApplicationListener<ApplicationStartedEvent> {

    private final CompositeContainer compositeContainer;

    @Override
    public void onApplicationEvent(ApplicationStartedEvent event) {
        compositeContainer.init(event.getApplicationContext());
    }
}