package com.ticketflow.redisson.servicelock;

import org.redisson.api.RLock;

import java.util.concurrent.TimeUnit;

/**
 * 分布式锁统一契约接口。
 * <p>
 * 各实现类包装 Redisson 原生锁对象，由 ServiceLockFactory 按 LockType 分发。
 */
public interface ServiceLocker {

    /**
     * 获取原生锁对象
     *
     * @param lockKey 锁的 key
     * @return RLock 原生锁
     */
    RLock getLock(String lockKey);

    /**
     * 尝试加锁
     *
     * @param lockKey  锁的 key
     * @param unit     时间单位
     * @param waitTime 等待时间
     * @return 是否获取成功
     */
    boolean tryLock(String lockKey, TimeUnit unit, long waitTime);

    /**
     * 释放锁
     *
     * @param lockKey 锁的 key
     */
    void unlock(String lockKey);
}
