package com.ticketflow.initialize;

import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;

/**
 * 启动初始化执行器：按 order 升序执行所有 {@link StartupTask}。
 * <p>
 * 只保留 PostConstruct 这一个阶段的语义：启动任务都是「容器就绪前必须完成」的初始化，
 * 不存在需要等事件通知才执行的场景，因此不需要额外的阶段编排。
 */
@Component
public class StartupTaskRunner {

    private final List<StartupTask> startupTasks;

    public StartupTaskRunner(List<StartupTask> startupTasks) {
        // 拷贝一份：容器注入的是它自己的可变 List，直接持有会让外部改动影响启动顺序
        this.startupTasks = startupTasks == null ? List.of() : List.copyOf(startupTasks);
    }

    @PostConstruct
    public void run() {
        startupTasks.stream()
                .sorted(Comparator.comparingInt(StartupTask::order))
                .forEach(StartupTask::init);
    }
}