package com.ticketflow.namefactory;

import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 通用命名线程工厂。为任意线程池提供可辨识的线程名与统一的守护线程语义，
 * 取代各处手写的 {@code r -> new Thread(r, "xxx")} 样板代码。
 * <p>
 * 线程名格式：{@code <name>-thread-<n>}（如 {@code order-program-sync-task-thread-1}），
 * 便于日志与 jstack 排查时直接定位到所属线程池。
 */
public class NamedThreadFactory implements ThreadFactory {

    private final String namePrefix;
    private final AtomicInteger threadNumber = new AtomicInteger(1);
    private final boolean daemon;

    public NamedThreadFactory(String name) {
        this(name, true);
    }

    public NamedThreadFactory(String name, boolean daemon) {
        this.namePrefix = name + "-thread-";
        this.daemon = daemon;
    }

    @Override
    public Thread newThread(Runnable r) {
        Thread t = new Thread(r, namePrefix + threadNumber.getAndIncrement());
        // 异步任务线程统一设为守护线程：否则线程池未显式 shutdown 时会阻止 JVM 退出
        t.setDaemon(daemon);
        return t;
    }
}
