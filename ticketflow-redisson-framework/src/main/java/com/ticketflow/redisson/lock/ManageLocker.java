package com.ticketflow.redisson.lock;

import org.redisson.api.RedissonClient;

import java.util.Map;

import static com.ticketflow.redisson.lock.LockType.Reentrant;
import static com.ticketflow.redisson.lock.LockType.Write;

/**
 * 分布式锁管理器——启动时创建 2 种实际使用的 Redisson Locker 并缓存。
 * <p>
 * Reentrant — 默认，可重入，适合普通互斥（订单创建、支付回调与取消互斥）
 * Write     — 读写锁写锁，写独占（ProgramCategoryService 全量加载写缓存）
 * <p>
 * ServiceLockFactory 通过策略模式选择对应的 locker。
 * 为什么启动时就建好并缓存：如果每次加锁都 new 一个 Locker，高并发下创建开销浪费且没必要——Redisson 的锁对象是轻量壳，复用同一个即可。用 Map 缓存 = 用空间换时间。
 */
public class ManageLocker {

    private final Map<LockType, ServiceLocker> lockerCache;

    public ManageLocker(RedissonClient redissonClient) {
        this.lockerCache = Map.of(
                Reentrant, new RedissonReentrantLocker(redissonClient),
                Write, new RedissonWriteLocker(redissonClient));
    }

    public ServiceLocker getReentrantLocker() {
        return lockerCache.get(Reentrant);
    }

    public ServiceLocker getWriteLocker() {
        return lockerCache.get(Write);
    }
}
