package com.ticketflow.initialize;

/**
 * 启动初始化任务。
 * <p>
 * 只保留实际使用的一阶段（PostConstruct）：容器启动、所有 Bean 初始化完成后，
 * 按 order 升序依次执行 init()。
 */
public interface StartupTask {

    /**
     * 执行顺序，值越小越先执行。
     */
    int order();

    /**
     * 初始化逻辑。
     */
    void init();
}