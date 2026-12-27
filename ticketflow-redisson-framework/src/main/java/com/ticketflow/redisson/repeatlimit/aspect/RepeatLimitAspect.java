/**
 * @RepeatLimit 注解的 AOP 实现——基于分布式锁的防重复提交。
 * <p>
 * 流程：@RepeatLimit → 本地锁（防止同 JVM 并发）→ 分布式锁（跨进程互斥）→
 * 执行成功后在 Redis 中标记去重（setIfAbsent + ttl）
 * <p>
 * 在锁超时/失败时抛出 TicketFlowFrameException
 */
package com.ticketflow.redisson.repeatlimit.aspect;

import com.ticketflow.redisson.constant.LockInfoHandleType;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.redisson.handler.RedissonBucketClient;
import com.ticketflow.redisson.lock.LocalLockCache;
import com.ticketflow.redisson.lockinfo.LockInfoHandle;
import com.ticketflow.redisson.lockinfo.LockInfoHandleFactory;
import com.ticketflow.redisson.repeatlimit.annotation.RepeatLimit;
import com.ticketflow.redisson.lock.LockType;
import com.ticketflow.redisson.lock.ServiceLocker;
import com.ticketflow.redisson.lock.ServiceLockFactory;
import com.ticketflow.redisson.util.AspectAnnotationUtils;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.core.annotation.Order;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import static com.ticketflow.redisson.repeatlimit.constant.RepeatLimitRedisKeys.PREFIX_NAME;
import static com.ticketflow.redisson.repeatlimit.constant.RepeatLimitRedisKeys.SUCCESS_FLAG;

/**
 * 两层防重锁设计：
 * 第一层 — 本地 ReentrantLock（快速失败，同 JVM 内并发）
 * 第二层 — Redis Reentrant Lock + tryLock(0)（非阻塞快速失败，跨进程互斥）
 *
 * 切面顺序由 {@code @Order(-11)} 指定，确保在事务拦截器之前获取锁。
 */
@Slf4j
@Aspect
@Order(-11)
@AllArgsConstructor
public class RepeatLimitAspect {

    private final LocalLockCache localLockCache;

    private final LockInfoHandleFactory lockInfoHandleFactory;

    private final ServiceLockFactory serviceLockFactory;

    private final RedissonBucketClient redissonDataHandle;


    /**
     * 方法级 {@code @RepeatLimit} 切面：本地锁 + 分布式锁防并发，durationTime &gt; 0 时
     * 业务成功后写入幂等标记并在窗口内拒绝重复请求。
     *
     * @param joinPoint   连接点
     * @param repeatLimit 方法上的防重注解
     * @return 业务方法返回值
     * @throws Throwable 业务方法异常或重复请求异常
     */
    @Around("@annotation(repeatLimit)")
    public Object around(ProceedingJoinPoint joinPoint, RepeatLimit repeatLimit) throws Throwable {
        return executeWithLimit(joinPoint, repeatLimit);
    }

    /**
     * 类级 @RepeatLimit 支持：类注解作为默认配置；方法上已有 @RepeatLimit 时直接放行，
     * 交由方法级切面处理（避免双重加锁），语义与 @Transactional 一致（方法级覆盖类级）。
     *
     * @param joinPoint   连接点
     * @param repeatLimit 类上的防重注解
     * @return 业务方法返回值
     * @throws Throwable 业务方法异常或重复请求异常
     */
    @Around("@within(repeatLimit)")
    public Object aroundClass(ProceedingJoinPoint joinPoint, RepeatLimit repeatLimit) throws Throwable {
        if (AspectAnnotationUtils.isMethodAnnotated(joinPoint, RepeatLimit.class)) {
            return joinPoint.proceed();
        }
        return executeWithLimit(joinPoint, repeatLimit);
    }

    private Object executeWithLimit(ProceedingJoinPoint joinPoint, RepeatLimit repeatLimit) throws Throwable {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            log.warn("repeatLimit:{} 在已开启的事务内获取，幂等标记写入可能早于事务提交；请将 @RepeatLimit 与 @Transactional 标注在同一方法",
                    repeatLimit.name());
        }
        long durationTime = repeatLimit.durationTime();
        String message = repeatLimit.message();
        Object obj;
        LockInfoHandle lockInfoHandle = lockInfoHandleFactory.getLockInfoHandle(LockInfoHandleType.REPEAT_EXECUTE_LIMIT);
        String lockName = lockInfoHandle.getLockName(joinPoint, repeatLimit.name(), repeatLimit.keys());
        String repeatFlagName = PREFIX_NAME + lockName;
        // durationTime=0 时不写幂等标记，GET 恒为 null；跳过幂等标识查询以省 2 次 Redis 往返，
        // 仍保留本地锁 + 分布式锁防并发（并发语义不变）
        boolean needIdempotentCheck = durationTime > 0;
        if (needIdempotentCheck) {
            String flagObject = redissonDataHandle.get(repeatFlagName);
            // 如果幂等标识的值为success，说明已经有请求在执行了，这次请求直接结束
            if (SUCCESS_FLAG.equals(flagObject)) {
                throw new TicketFlowFrameException(message);
            }
        }
        ReentrantLock localLock = localLockCache.getLock(lockName, false);
        boolean localLockResult = localLock.tryLock();
        // 如果上锁失败，说明已经有请求在执行了，这次请求直接结束
        if (!localLockResult) {
            throw new TicketFlowFrameException(message);
        }
        try {
            ServiceLocker lock = serviceLockFactory.getLock(LockType.Reentrant);
            boolean result = lock.tryLock(lockName, TimeUnit.SECONDS, 0);
            if (result) {
                try {
                    // 再次获取幂等标识（锁内二次校验）：GET 在锁外与拿到锁之间可能被并发请求置位，
                    // 该语义有测试契约（successFlagSetBetweenLocksShouldRejectInsideDistributedLock）保护，保留。
                    if (needIdempotentCheck) {
                        String flagObject = redissonDataHandle.get(repeatFlagName);
                        // 如果幂等标识的值为success，说明已经有请求在执行了，这次请求直接结束
                        if (SUCCESS_FLAG.equals(flagObject)) {
                            throw new TicketFlowFrameException(message);
                        }
                    }
                    obj = joinPoint.proceed();
                    if (durationTime > 0) {
                        // 事务同步：若外层仍有未提交事务，延迟到 afterCommit 再写幂等标记，
                        // 避免"事务回滚但幂等标记已置成功"导致后续请求被误拒
                        writeIdempotentFlagAfterCommit(repeatFlagName, durationTime);
                    }
                    return obj;
                } finally {
                    try {
                        lock.unlock(lockName);
                    } catch (Exception unlockError) {
                        // 解锁失败不能覆盖业务异常/结果，锁本身有租约超时兜底
                        log.error("释放 repeatLimit 分布式锁失败 lockName : {}", lockName, unlockError);
                    }
                }
            } else {
                throw new TicketFlowFrameException(message);
            }
        } finally {
            localLock.unlock();
        }
    }

    /**
     * 幂等标记写入：若事务仍处于激活状态，注册 afterCommit 回调延迟写入；
     * 否则（无事务或事务已提交）立即写入。
     */
    private void writeIdempotentFlagAfterCommit(String repeatFlagName, long durationTime) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    writeIdempotentFlag(repeatFlagName, durationTime);
                }
            });
        } else {
            writeIdempotentFlag(repeatFlagName, durationTime);
        }
    }

    private void writeIdempotentFlag(String repeatFlagName, long durationTime) {
        try {
            redissonDataHandle.set(repeatFlagName, SUCCESS_FLAG, durationTime, TimeUnit.SECONDS);
        } catch (Exception e) {
            log.error("getBucket error", e);
        }
    }
}