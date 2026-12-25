package com.ticketflow.program.domain;

/**
 * 本地锁内执行的动作。封装在锁保护下执行的任务逻辑。
 */
@FunctionalInterface
public interface LockedAction<V> {
    /**
     * 执行锁内动作
     * @return 结果
     */
    V execute();
}