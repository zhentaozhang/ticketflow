/**
 * @ServiceLock 注解的 AOP 实现——自动加锁 / 解锁 / 超时处理。
 * <p>
 * 流程：解析 @ServiceLock → LockInfoHandleFactory 获取锁信息 →
 * ServiceLockFactory 获取对应锁类型 → lock() → 执行业务 → unlock()
 * <p>
 * 锁等待超时时委托 LockTimeoutStrategy 处理（当前为快速失败）
 */
package com.ticketflow.redisson.lock.aspect;

import com.ticketflow.redisson.constant.LockInfoHandleType;
import com.ticketflow.redisson.lockinfo.LockInfoHandle;
import com.ticketflow.redisson.lockinfo.LockInfoHandleFactory;
import com.ticketflow.redisson.lock.LockType;
import com.ticketflow.redisson.lock.ServiceLocker;
import com.ticketflow.redisson.lock.annotation.ServiceLock;
import com.ticketflow.redisson.lock.ServiceLockFactory;
import com.ticketflow.redisson.util.AspectAnnotationUtils;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.annotation.Order;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.concurrent.TimeUnit;

/**
 * {@code @ServiceLock} 的 AOP 实现：解析锁 key → 抢锁 → 执行业务 → 释放锁并记录持锁时长。
 * <p>
 * 支持方法级与类级注解；类级切面遇到方法自身也有注解时放行，交由方法级切面处理。
 * 等待锁超时走 {@link LockTimeoutStrategy}（默认快速失败）。
 */
@Slf4j
@Aspect
@Order(-10)
public class ServiceLockAspect {

    /**
     * 锁持有时长指标名，与 {@code com.ticketflow.observability.Metrics#LOCK_HOLD_SECONDS} 一致。
     * <p>
     * 不直接引用那个常量：它所在的 spring-cloud-framework 依赖本模块（反向依赖会成环），
     * 而锁框架被所有服务共用，不能为了一个指标名把依赖方向拧过来。改名时两处必须同步。
     */
    private static final String LOCK_HOLD_SECONDS = "ticketflow_lock_hold_seconds";

    /** 标签名：锁场景（被拦截的方法名）。 */
    private static final String SCENE_TAG = "scene";

    private final LockInfoHandleFactory lockInfoHandleFactory;

    private final ServiceLockFactory serviceLockFactory;

    /**
     * 用 ObjectProvider 而不是直接注入：本类是红isson 框架里被手工 new 出来的 Bean，
     * 而 MeterRegistry 由各业务服务的 actuator 提供，框架模块不能硬依赖它必须存在。
     * 取不到时埋点静默降级（见 {@link #recordLockHold}）。
     */
    private final ObjectProvider<MeterRegistry> meterRegistryProvider;

    public ServiceLockAspect(LockInfoHandleFactory lockInfoHandleFactory,
                             ServiceLockFactory serviceLockFactory) {
        this(lockInfoHandleFactory, serviceLockFactory, null);
    }

    public ServiceLockAspect(LockInfoHandleFactory lockInfoHandleFactory,
                             ServiceLockFactory serviceLockFactory,
                             ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this.lockInfoHandleFactory = lockInfoHandleFactory;
        this.serviceLockFactory = serviceLockFactory;
        this.meterRegistryProvider = meterRegistryProvider;
    }

    private MeterRegistry meterRegistry() {
        return meterRegistryProvider == null ? null : meterRegistryProvider.getIfAvailable();
    }


    /**
     * 方法级 {@code @ServiceLock} 切面：解析锁 key → 按类型抢锁（tryLock，等待超时走
     * {@link LockTimeoutStrategy}，默认快速失败）→ 执行业务 → finally 解锁并记录持锁时长。
     *
     * @param joinPoint   连接点
     * @param serviceLock 方法上的锁注解
     * @return 业务方法返回值
     * @throws Throwable 业务方法抛出的异常
     */
    @Around("@annotation(serviceLock)")        // ① 拦截"方法上有注解"的调用
    public Object around(ProceedingJoinPoint joinPoint, ServiceLock serviceLock) throws Throwable {
        return lockAndProceed(joinPoint, serviceLock);
    }

    /**
     * 类级 {@code @ServiceLock} 切面：若方法自身也标注了 {@code @ServiceLock} 则直接放行，
     * 交由 {@link #around} 处理，避免同一调用叠加两把锁。
     *
     * @param joinPoint   连接点
     * @param serviceLock 类上的锁注解
     * @return 业务方法返回值
     * @throws Throwable 业务方法抛出的异常
     */
    @Around("@within(serviceLock)")            // ② 拦截"类上有注解"的调用
    public Object aroundClass(ProceedingJoinPoint joinPoint, ServiceLock serviceLock) throws Throwable {
        if (AspectAnnotationUtils.isMethodAnnotated(joinPoint, ServiceLock.class)) { // 方法自己也有注解？
            return joinPoint.proceed();        // → 放行，交给①处理，避免加两次锁
        }
        return lockAndProceed(joinPoint, serviceLock);
    }

    /**
     * 记录一次持锁时长。埋点失败绝不影响业务（锁已经释放，异常逃出去会盖掉真正的业务异常）。
     */
    private void recordLockHold(ProceedingJoinPoint joinPoint, long elapsedNanos) {
        try {
            MeterRegistry registry = meterRegistry();
            if (registry == null) {
                return;
            }
            Timer.builder(LOCK_HOLD_SECONDS)
                    .tag(SCENE_TAG, sceneOf(joinPoint))
                    .register(registry)
                    .record(elapsedNanos, TimeUnit.NANOSECONDS);
        } catch (RuntimeException ex) {
            log.debug("记录锁持有时长失败", ex);
        }
    }

    /**
     * 锁场景标签：取被拦截方法名。方法名是有限枚举（不会随时间线增长），
     * 且比锁名更贴近排查时的心智模型（"payCheck 的锁持了多久"）。
     */
    private String sceneOf(ProceedingJoinPoint joinPoint) {
        try {
            if (joinPoint.getSignature() instanceof MethodSignature methodSignature) {
                return methodSignature.getMethod().getName();
            }
            return joinPoint.getSignature().getName();
        } catch (Exception e) {
            return "unknown";
        }
    }

    private Object lockAndProceed(ProceedingJoinPoint joinPoint, ServiceLock serviceLock) throws Throwable {
        // ① 防呆：如果发现事务已经开了才来拿锁 → 时序错了，打 warn 提醒
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            log.warn("serviceLock:{} 在已开启的事务内获取，锁释放可能早于事务提交，存在竞态；请将 @ServiceLock 与 @Transactional 标注在同一方法",
                    serviceLock.name());
        }
        // ② 算锁 key
        LockInfoHandle lockInfoHandle = lockInfoHandleFactory.getLockInfoHandle(LockInfoHandleType.SERVICE_LOCK);
        String lockName = lockInfoHandle.getLockName(joinPoint, serviceLock.name(), serviceLock.keys());
        // ③ 读注解配置
        LockType lockType = serviceLock.lockType();
        long waitTime = serviceLock.waitTime();
        TimeUnit timeUnit = serviceLock.timeUnit();
        // ④ 按类型拿锁
        ServiceLocker lock = serviceLockFactory.getLock(lockType);
        // ⑤ 抢锁（tryLock 而非 lock！）
        boolean result = lock.tryLock(lockName, timeUnit, waitTime);

        if (result) {                        // 抢到了
            // 持锁时间：锁内只要混进一次远程调用，这里就会从毫秒跳到秒级。
            // 它比"tryLock 超时次数"更能定位问题——超时只说锁抢不到，不说锁被谁占了多久。
            long startNanos = System.nanoTime();
            try {
                return joinPoint.proceed();  // 放行：开事务 → 执行业务
            } finally {
                try {
                    lock.unlock(lockName);   // 业务（含事务提交）结束后解锁，finally 保证异常也解锁
                } catch (Exception unlockError) {
                    // 解锁失败不能盖掉业务异常：unlock 内部有两次 RTT，Redis 抖动时抛出的异常
                    // 会把真正的业务失败替换成"锁释放失败"，排障方向直接跑偏。
                    // 锁本身有看门狗/租约超时兜底，最坏情况是等到期自动释放。
                    log.error("释放 serviceLock 失败 lockName : {}", lockName, unlockError);
                }
                recordLockHold(joinPoint, System.nanoTime() - startNanos);
            }
        } else {                             // 没抢到（等满 waitTime）
            log.warn("Timeout while acquiring serviceLock:{}", lockName);
            serviceLock.lockTimeoutStrategy().handler(lockName);   // 默认：FAIL 抛异常
            // 兜底：就算超时策略实现不抛异常，也绝不在没拿到锁的情况下执行业务
            throw new RuntimeException(lockName + "请求频繁");
        }
    }
}