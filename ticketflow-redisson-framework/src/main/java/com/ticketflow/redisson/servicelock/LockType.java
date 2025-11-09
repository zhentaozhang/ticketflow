package com.ticketflow.redisson.servicelock;

/**
 * 分布式锁类型枚举。
 * <p>
 * Reentrant — 可重入锁（默认），Write — 读写锁的写锁
 */
public enum LockType {
    /**
     * 可重入锁
     */
    Reentrant,
    /**
     * 写锁
     */
    Write;

    LockType() {
    }

}
