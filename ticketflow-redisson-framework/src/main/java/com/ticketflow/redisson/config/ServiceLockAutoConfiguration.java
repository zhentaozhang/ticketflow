package com.ticketflow.redisson.config;

import com.ticketflow.redisson.constant.LockInfoType;
import com.ticketflow.redisson.core.ManageLocker;
import com.ticketflow.redisson.lockinfo.LockInfoHandle;
import com.ticketflow.redisson.lockinfo.factory.LockInfoHandleFactory;
import com.ticketflow.redisson.lockinfo.impl.ServiceLockInfoHandle;
import com.ticketflow.redisson.servicelock.aspect.ServiceLockAspect;
import com.ticketflow.redisson.servicelock.factory.ServiceLockFactory;
import com.ticketflow.redisson.util.ServiceLockTool;
import org.redisson.api.RedissonClient;
import org.springframework.context.annotation.Bean;

/**
 * 分布式锁自动配置——注册 ManageLocker / ServiceLockFactory / ServiceLockAspect / ServiceLockTool。
 * <p>
 * 按 LockInfoType.SERVICE_LOCK 注册 ServiceLockInfoHandle 到 LockInfoHandleFactory
 */
public class ServiceLockAutoConfiguration {

    @Bean(LockInfoType.SERVICE_LOCK)
    public LockInfoHandle serviceLockInfoHandle() {
        return new ServiceLockInfoHandle();
    }

    @Bean
    public ManageLocker manageLocker(RedissonClient redissonClient) {
        return new ManageLocker(redissonClient);
    }

    @Bean
    public ServiceLockFactory serviceLockFactory(ManageLocker manageLocker) {
        return new ServiceLockFactory(manageLocker);
    }

    @Bean
    public ServiceLockAspect serviceLockAspect(LockInfoHandleFactory lockInfoHandleFactory, ServiceLockFactory serviceLockFactory) {
        return new ServiceLockAspect(lockInfoHandleFactory, serviceLockFactory);
    }

    @Bean
    public ServiceLockTool serviceLockUtil(LockInfoHandleFactory lockInfoHandleFactory, ServiceLockFactory serviceLockFactory) {
        return new ServiceLockTool(lockInfoHandleFactory, serviceLockFactory);
    }
}
