package com.ticketflow.redisson.config;

import com.ticketflow.redisson.constant.LockInfoType;
import com.ticketflow.redisson.handle.RedissonDataHandle;
import com.ticketflow.redisson.locallock.LocalLockCache;
import com.ticketflow.redisson.lockinfo.LockInfoHandle;
import com.ticketflow.redisson.lockinfo.LockInfoHandleFactory;
import com.ticketflow.redisson.lockinfo.RepeatLimitLockInfoHandle;
import com.ticketflow.redisson.repeatlimit.aspect.RepeatLimitAspect;
import com.ticketflow.redisson.lock.ServiceLockFactory;
import org.springframework.context.annotation.Bean;

/**
 * 防重复执行自动配置——注册 RepeatLimitAspect。
 * <p>
 * 按 LockInfoType.REPEAT_EXECUTE_LIMIT 注册 RepeatLimitLockInfoHandle
 * 到 LockInfoHandleFactory，同时注入 LocalLockCache / RedissonDataHandle
 */
public class RepeatLimitAutoConfiguration {

    @Bean(LockInfoType.REPEAT_EXECUTE_LIMIT)
    public LockInfoHandle repeatExecuteLimitHandle() {
        return new RepeatLimitLockInfoHandle();
    }

    @Bean
    public RepeatLimitAspect repeatExecuteLimitAspect(LocalLockCache localLockCache,
                                                             LockInfoHandleFactory lockInfoHandleFactory,
                                                             ServiceLockFactory serviceLockFactory,
                                                             RedissonDataHandle redissonDataHandle) {
        return new RepeatLimitAspect(localLockCache, lockInfoHandleFactory, serviceLockFactory, redissonDataHandle);
    }
}
    