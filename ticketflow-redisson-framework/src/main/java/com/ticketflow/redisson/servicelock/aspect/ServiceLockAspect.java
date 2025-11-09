/**
 * @ServiceLock 注解的 AOP 实现——自动加锁 / 解锁 / 超时处理。
 * <p>
 * 流程：解析 @ServiceLock → LockInfoHandleFactory 获取锁信息 →
 * ServiceLockFactory 获取对应锁类型 → lock() → 执行业务 → unlock()
 * <p>
 * 锁等待超时时委托 LockTimeOutStrategy 处理（当前为快速失败）
 */
package com.ticketflow.redisson.servicelock.aspect;

import com.ticketflow.redisson.constant.LockInfoType;
import com.ticketflow.redisson.lockinfo.LockInfoHandle;
import com.ticketflow.redisson.lockinfo.factory.LockInfoHandleFactory;
import com.ticketflow.redisson.servicelock.LockType;
import com.ticketflow.redisson.servicelock.ServiceLocker;
import com.ticketflow.redisson.servicelock.annotion.ServiceLock;
import com.ticketflow.redisson.servicelock.factory.ServiceLockFactory;
import com.ticketflow.redisson.util.AspectAnnotationUtils;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.core.annotation.Order;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.concurrent.TimeUnit;

/**
 *
 **/
@Slf4j
@Aspect
@Order(-10)
@AllArgsConstructor
public class ServiceLockAspect {

    private final LockInfoHandleFactory lockInfoHandleFactory;

    private final ServiceLockFactory serviceLockFactory;


    @Around("@annotation(servicelock)")        // ① 拦截"方法上有注解"的调用
    public Object around(ProceedingJoinPoint joinPoint, ServiceLock servicelock) throws Throwable {
        return lockAndProceed(joinPoint, servicelock);
    }

    @Around("@within(servicelock)")            // ② 拦截"类上有注解"的调用
    public Object aroundClass(ProceedingJoinPoint joinPoint, ServiceLock servicelock) throws Throwable {
        if (AspectAnnotationUtils.isMethodAnnotated(joinPoint, ServiceLock.class)) { // 方法自己也有注解？
            return joinPoint.proceed();        // → 放行，交给①处理，避免加两次锁
        }
        return lockAndProceed(joinPoint, servicelock);
    }

    private Object lockAndProceed(ProceedingJoinPoint joinPoint, ServiceLock servicelock) throws Throwable {
        // ① 防呆：如果发现事务已经开了才来拿锁 → 时序错了，打 warn 提醒
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            log.warn("serviceLock:{} 在已开启的事务内获取，锁释放可能早于事务提交，存在竞态；请将 @ServiceLock 与 @Transactional 标注在同一方法",
                    servicelock.name());
        }
        // ② 算锁 key
        LockInfoHandle lockInfoHandle = lockInfoHandleFactory.getLockInfoHandle(LockInfoType.SERVICE_LOCK);
        String lockName = lockInfoHandle.getLockName(joinPoint, servicelock.name(), servicelock.keys());
        // ③ 读注解配置
        LockType lockType = servicelock.lockType();
        long waitTime = servicelock.waitTime();
        TimeUnit timeUnit = servicelock.timeUnit();
        // ④ 按类型拿锁
        ServiceLocker lock = serviceLockFactory.getLock(lockType);
        // ⑤ 抢锁（tryLock 而非 lock！）
        boolean result = lock.tryLock(lockName, timeUnit, waitTime);

        if (result) {                        // 抢到了
            try {
                return joinPoint.proceed();  // 放行：开事务 → 执行业务
            } finally {
                lock.unlock(lockName);       // 业务（含事务提交）结束后解锁，finally 保证异常也解锁
            }
        } else {                             // 没抢到（等满 waitTime）
            log.warn("Timeout while acquiring serviceLock:{}", lockName);
            servicelock.lockTimeoutStrategy().handler(lockName);   // 默认：FAIL 抛异常
            // 兜底：就算超时策略实现不抛异常，也绝不在没拿到锁的情况下执行业务
            throw new RuntimeException(lockName + "请求频繁");
        }
    }
}
