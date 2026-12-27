package com.ticketflow.redisson.repeatlimit.aspect;

import com.ticketflow.redisson.handler.RedissonBucketClient;
import com.ticketflow.redisson.lock.LocalLockCache;
import com.ticketflow.redisson.lockinfo.LockInfoHandle;
import com.ticketflow.redisson.lockinfo.LockInfoHandleFactory;
import com.ticketflow.redisson.repeatlimit.annotation.RepeatLimit;
import com.ticketflow.redisson.lock.LockType;
import com.ticketflow.redisson.lock.ServiceLocker;
import com.ticketflow.redisson.lock.ServiceLockFactory;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import static com.ticketflow.redisson.repeatlimit.constant.RepeatLimitRedisKeys.PREFIX_NAME;
import static com.ticketflow.redisson.repeatlimit.constant.RepeatLimitRedisKeys.SUCCESS_FLAG;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @RepeatLimit 切面测试：已有成功标记/本地锁不可用/分布式锁不可用均拒绝；成功标记写入取决于 durationTime；类级与方法级注解不叠加。
 */
@ExtendWith(MockitoExtension.class)
class RepeatLimitAspectTest {

    @Mock
    private LocalLockCache localLockCache;

    @Mock
    private LockInfoHandleFactory lockInfoHandleFactory;

    @Mock
    private ServiceLockFactory serviceLockFactory;

    @Mock
    private RedissonBucketClient redissonDataHandle;

    private static final String LOCK_NAME = "order-create";

    private RepeatLimitAspect aspect() {
        return new RepeatLimitAspect(localLockCache, lockInfoHandleFactory, serviceLockFactory, redissonDataHandle);
    }

    private LockInfoHandle stubLockName() {
        LockInfoHandle lockInfoHandle = mock(LockInfoHandle.class);
        when(lockInfoHandleFactory.getLockInfoHandle(anyString())).thenReturn(lockInfoHandle);
        when(lockInfoHandle.getLockName(any(), anyString(), any())).thenReturn(LOCK_NAME);
        return lockInfoHandle;
    }

    private void stubLocalLockFree() {
        when(localLockCache.getLock(anyString(), anyBoolean())).thenReturn(new ReentrantLock());
    }

    private RepeatLimit stubRepeatLimit(long durationTime) {
        RepeatLimit repeatLimit = mock(RepeatLimit.class);
        when(repeatLimit.name()).thenReturn("order_create");
        when(repeatLimit.keys()).thenReturn(new String[]{"#orderId"});
        when(repeatLimit.durationTime()).thenReturn(durationTime);
        when(repeatLimit.message()).thenReturn("提交频繁，请稍后重试");
        return repeatLimit;
    }

    private ProceedingJoinPoint joinPointReturning(Object value) throws Throwable {
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        when(joinPoint.proceed()).thenReturn(value);
        return joinPoint;
    }

    @Test
    void existingSuccessFlagShouldRejectBeforeAcquiringAnyLock() throws Throwable {
        stubLockName();
        when(redissonDataHandle.get(PREFIX_NAME + LOCK_NAME)).thenReturn(SUCCESS_FLAG);
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        RepeatLimit repeatLimit = stubRepeatLimit(10L);

        assertThrows(RuntimeException.class, () -> aspect().around(joinPoint, repeatLimit));
        verify(localLockCache, never()).getLock(anyString(), anyBoolean());
        verify(joinPoint, never()).proceed();
    }

    @Test
    void localLockUnavailableShouldRejectWithoutDistributedLock() throws Throwable {
        stubLockName();
        when(redissonDataHandle.get(PREFIX_NAME + LOCK_NAME)).thenReturn(null);
        ReentrantLock occupiedLock = mock(ReentrantLock.class);
        when(occupiedLock.tryLock()).thenReturn(false);
        when(localLockCache.getLock(anyString(), anyBoolean())).thenReturn(occupiedLock);
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        RepeatLimit repeatLimit = stubRepeatLimit(10L);

        assertThrows(RuntimeException.class, () -> aspect().around(joinPoint, repeatLimit));
        verify(serviceLockFactory, never()).getLock(any());
        verify(joinPoint, never()).proceed();
    }

    @Test
    void distributedLockUnavailableShouldRejectWithoutExecuting() throws Throwable {
        stubLockName();
        when(redissonDataHandle.get(PREFIX_NAME + LOCK_NAME)).thenReturn(null);
        stubLocalLockFree();
        ServiceLocker serviceLocker = mock(ServiceLocker.class);
        when(serviceLockFactory.getLock(LockType.Reentrant)).thenReturn(serviceLocker);
        when(serviceLocker.tryLock(LOCK_NAME, TimeUnit.SECONDS, 0)).thenReturn(false);
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        RepeatLimit repeatLimit = stubRepeatLimit(10L);

        assertThrows(RuntimeException.class, () -> aspect().around(joinPoint, repeatLimit));
        verify(joinPoint, never()).proceed();
    }

    @Test
    void successFlagSetBetweenLocksShouldRejectInsideDistributedLock() throws Throwable {
        stubLockName();
        when(redissonDataHandle.get(PREFIX_NAME + LOCK_NAME)).thenReturn(null, SUCCESS_FLAG);
        stubLocalLockFree();
        ServiceLocker serviceLocker = mock(ServiceLocker.class);
        when(serviceLockFactory.getLock(LockType.Reentrant)).thenReturn(serviceLocker);
        when(serviceLocker.tryLock(LOCK_NAME, TimeUnit.SECONDS, 0)).thenReturn(true);
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        RepeatLimit repeatLimit = stubRepeatLimit(10L);

        assertThrows(RuntimeException.class, () -> aspect().around(joinPoint, repeatLimit));
        verify(joinPoint, never()).proceed();
        verify(serviceLocker).unlock(LOCK_NAME);
    }

    @Test
    void successShouldWriteIdempotentFlagWhenDurationPositive() throws Throwable {
        stubLockName();
        when(redissonDataHandle.get(PREFIX_NAME + LOCK_NAME)).thenReturn(null);
        stubLocalLockFree();
        ServiceLocker serviceLocker = mock(ServiceLocker.class);
        when(serviceLockFactory.getLock(LockType.Reentrant)).thenReturn(serviceLocker);
        when(serviceLocker.tryLock(LOCK_NAME, TimeUnit.SECONDS, 0)).thenReturn(true);
        ProceedingJoinPoint joinPoint = joinPointReturning("ok");
        RepeatLimit repeatLimit = stubRepeatLimit(10L);

        assertEquals("ok", aspect().around(joinPoint, repeatLimit));
        verify(redissonDataHandle).set(PREFIX_NAME + LOCK_NAME, SUCCESS_FLAG, 10L, TimeUnit.SECONDS);
        verify(serviceLocker).unlock(LOCK_NAME);
    }

    @Test
    void successShouldNotWriteIdempotentFlagWhenDurationZero() throws Throwable {
        stubLockName();
        stubLocalLockFree();
        ServiceLocker serviceLocker = mock(ServiceLocker.class);
        when(serviceLockFactory.getLock(LockType.Reentrant)).thenReturn(serviceLocker);
        when(serviceLocker.tryLock(LOCK_NAME, TimeUnit.SECONDS, 0)).thenReturn(true);
        ProceedingJoinPoint joinPoint = joinPointReturning("ok");
        RepeatLimit repeatLimit = stubRepeatLimit(0L);

        assertEquals("ok", aspect().around(joinPoint, repeatLimit));
        verify(redissonDataHandle, never()).set(anyString(), anyString(), anyLong(), any());
        verify(serviceLocker).unlock(LOCK_NAME);
    }

    @Test
    void classLevelAnnotationShouldPassThroughWhenMethodAnnotated() throws Throwable {
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        Method annotatedMethod = ClassLevelTarget.class.getMethod("methodAnnotated");
        when(signature.getMethod()).thenReturn(annotatedMethod);
        when(joinPoint.getSignature()).thenReturn(signature);
        when(joinPoint.proceed()).thenReturn("ok");

        assertEquals("ok", aspect().aroundClass(joinPoint, mock(RepeatLimit.class)));
        verify(serviceLockFactory, never()).getLock(any());
        verify(redissonDataHandle, never()).get(anyString());
    }

    @Test
    void classLevelAnnotationShouldApplyLimitWhenMethodNotAnnotated() throws Throwable {
        stubLockName();
        stubLocalLockFree();
        ServiceLocker serviceLocker = mock(ServiceLocker.class);
        when(serviceLockFactory.getLock(LockType.Reentrant)).thenReturn(serviceLocker);
        when(serviceLocker.tryLock(LOCK_NAME, TimeUnit.SECONDS, 0)).thenReturn(true);
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        Method bizMethod = ClassLevelTarget.class.getMethod("biz");
        when(signature.getMethod()).thenReturn(bizMethod);
        when(joinPoint.getSignature()).thenReturn(signature);
        when(joinPoint.getTarget()).thenReturn(new ClassLevelTarget());
        when(joinPoint.proceed()).thenReturn("ok");
        RepeatLimit repeatLimit = stubRepeatLimit(0L);

        assertEquals("ok", aspect().aroundClass(joinPoint, repeatLimit));
        // durationTime=0 时不写幂等标记，跳过幂等标识 GET（省 Redis 往返）
        verify(redissonDataHandle, never()).get(anyString());
        verify(serviceLocker).unlock(LOCK_NAME);
    }

    static class ClassLevelTarget {
        public String biz() {
            return "ok";
        }

        @RepeatLimit(keys = {"#orderId"})
        public String methodAnnotated() {
            return "ok";
        }
    }
}
