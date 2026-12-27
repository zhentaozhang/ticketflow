package com.ticketflow.redisson.util;

import com.ticketflow.redisson.constant.LockInfoHandleType;
import com.ticketflow.redisson.lockinfo.LockInfoHandle;
import com.ticketflow.redisson.lockinfo.LockInfoHandleFactory;
import com.ticketflow.redisson.lock.LockType;
import com.ticketflow.redisson.lock.ServiceLocker;
import com.ticketflow.redisson.lock.ServiceLockFactory;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;

import java.util.concurrent.TimeUnit;

/**
 * 分布式锁编程式工具——方便在非注解方法中直接使用锁。
 * <p>
 * 内部组合 ServiceLockFactory + LockInfoHandleFactory，
 * 提供 getLock() 获取 RLock 原生锁及带等待上限和保护机制的 tryLock()。
 */
@Slf4j
@AllArgsConstructor
public class ServiceLockTool {

    /**
     * 缓存重建锁的默认等待上限（毫秒）。
     * 数据库单次查询通常 < 20ms，等待 500ms 具备充足冗余，同时保护 Web 容器工作线程不被占满。
     */
    private static final long DEFAULT_LOCK_WAIT_MILLIS = 500L;

    private final LockInfoHandleFactory lockInfoHandleFactory;

    private final ServiceLockFactory serviceLockFactory;

    /**
     * 获得锁（由业务名 + 标识拼接锁名）。
     *
     * @param lockType 锁类型
     * @param name     锁的业务名
     * @param keys     锁的标识
     * @return Redisson 锁对象
     */
    public RLock getLock(LockType lockType, String name, String[] keys) {
        LockInfoHandle lockInfoHandle = lockInfoHandleFactory.getLockInfoHandle(LockInfoHandleType.SERVICE_LOCK);
        String lockName = lockInfoHandle.buildLockName(name, keys);
        ServiceLocker lock = serviceLockFactory.getLock(lockType);
        return lock.getLock(lockName);
    }

    /**
     * 获得锁（使用已拼好的锁名）。
     *
     * @param lockType 锁类型
     * @param lockName 锁名
     * @return Redisson 锁对象
     */
    public RLock getLock(LockType lockType, String lockName) {
        ServiceLocker lock = serviceLockFactory.getLock(lockType);
        return lock.getLock(lockName);
    }

    /**
     * 带等待上限的加锁，用于“等锁只是为了拿到别人算好的缓存”这类单飞场景。
     * <p>
     * 为什么这些内部锁也要有上限：它们保护的是“从 DB 重建缓存”这段重活（比如一个票档两万个座位），
     * 正常几十到几百毫秒就结束了；等满 10 秒说明持有锁的那个请求已经卡住。
     * 这时候继续等下去只会把自己的线程也堆在锁上，最后还是把服务拖垮。
     * <p>
     * 拿不到锁时调用方应当：<b>再查一次缓存</b>（有可能刚好被填好），
     * 仍然没有就快速失败——<b>不要改成无锁重建</b>，那等于把数据库也一起拖下水。
     *
     * @param lock     通过 {@link #getLock} 得到的锁
     * @param lockDesc 仅用于日志的锁描述
     * @return true = 已持有锁（调用方必须在 finally 里释放）；false = 没拿到，不要释放
     */
    public boolean tryLock(RLock lock, String lockDesc) {
        return tryLock(lock, lockDesc, DEFAULT_LOCK_WAIT_MILLIS, TimeUnit.MILLISECONDS);
    }

    /**
     * 带自定义等待上限的加锁：中断或异常时返回 false 并记日志，不抛出。
     *
     * @param lock     通过 {@link #getLock} 得到的锁
     * @param lockDesc 仅用于日志的锁描述
     * @param waitTime 等待时间上限
     * @param timeUnit 时间单位
     * @return true = 已持有锁（调用方必须在 finally 里释放）；false = 没拿到，不要释放
     */
    public boolean tryLock(RLock lock, String lockDesc, long waitTime, TimeUnit timeUnit) {
        try {
            if (lock.tryLock(waitTime, timeUnit)) {
                return true;
            }
            log.warn("等待锁超时(快速失败)，调用方将再查一次缓存 lock : {}", lockDesc);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("等待锁被中断 lock : {}", lockDesc, e);
        } catch (Exception e) {
            log.error("获取锁异常 lock : {}", lockDesc, e);
        }
        return false;
    }
}