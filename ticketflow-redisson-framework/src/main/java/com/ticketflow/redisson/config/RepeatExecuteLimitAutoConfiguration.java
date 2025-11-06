package com.ticketflow.redisson.config;

import com.ticketflow.redisson.constant.LockInfoType;
import com.ticketflow.redisson.handle.RedissonDataHandle;
import com.ticketflow.redisson.locallock.LocalLockCache;
import com.ticketflow.redisson.lockinfo.LockInfoHandle;
import com.ticketflow.redisson.lockinfo.factory.LockInfoHandleFactory;
import com.ticketflow.redisson.lockinfo.impl.RepeatExecuteLimitLockInfoHandle;
import com.ticketflow.redisson.repeatexecutelimit.aspect.RepeatExecuteLimitAspect;
import com.ticketflow.redisson.servicelock.factory.ServiceLockFactory;
import org.springframework.context.annotation.Bean;

/**
 * 防重复执行自动配置——注册 RepeatExecuteLimitAspect。
 * <p>
 * 按 LockInfoType.REPEAT_EXECUTE_LIMIT 注册 RepeatExecuteLimitLockInfoHandle
 * 到 LockInfoHandleFactory，同时注入 LocalLockCache / RedissonDataHandle
 */
public class RepeatExecuteLimitAutoConfiguration {

    @Bean(LockInfoType.REPEAT_EXECUTE_LIMIT)
    public LockInfoHandle repeatExecuteLimitHandle() {
        return new RepeatExecuteLimitLockInfoHandle();
    }

    @Bean
    public RepeatExecuteLimitAspect repeatExecuteLimitAspect(LocalLockCache localLockCache,
                                                             LockInfoHandleFactory lockInfoHandleFactory,
                                                             ServiceLockFactory serviceLockFactory,
                                                             RedissonDataHandle redissonDataHandle) {
        return new RepeatExecuteLimitAspect(localLockCache, lockInfoHandleFactory, serviceLockFactory, redissonDataHandle);
    }
}
    