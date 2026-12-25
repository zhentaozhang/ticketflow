package com.ticketflow.redisson.lock;


/**
 * 锁超时处理器接口——由 LockTimeoutStrategy 实现。
 * <p>
 * handler(lockName) 在锁等待超时时被调用，决定是重试 / 快速失败 / 阻塞等待
 */
public interface LockTimeoutHandler {

    /**
     * 处理
     *
     * @param lockName 锁名
     *
     */
    void handler(String lockName);
}
