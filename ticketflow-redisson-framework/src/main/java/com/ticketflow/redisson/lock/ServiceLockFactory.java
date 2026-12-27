package com.ticketflow.redisson.lock;

import lombok.AllArgsConstructor;

/**
 * 分布式锁类型工厂——策略模式。
 * <p>
 * 根据 LockType 从 ManageLocker 缓存中选取对应的 ServiceLocker 实现。
 * 调用方（@ServiceLock 切面 / ServiceLockTool）只需传入 LockType，
 * 无需关心锁的具体实现（Reentrant/Write）。
 */
@AllArgsConstructor
public class ServiceLockFactory {

    private final ManageLocker manageLocker;


    /**
     * 按锁类型返回对应的锁实现。
     *
     * @param lockType 锁类型（Write 或 Reentrant）
     * @return 锁实现
     */
    public ServiceLocker getLock(LockType lockType) {
        return switch (lockType) {
            case Write -> manageLocker.getWriteLocker();
            default -> manageLocker.getReentrantLocker();
        };
    }
}
