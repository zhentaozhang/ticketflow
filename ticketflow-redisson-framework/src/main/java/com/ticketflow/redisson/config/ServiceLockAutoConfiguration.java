package com.ticketflow.redisson.config;

import com.ticketflow.redisson.constant.LockInfoType;
import com.ticketflow.redisson.core.ManageLocker;
import com.ticketflow.redisson.lockinfo.LockInfoHandle;
import com.ticketflow.redisson.lockinfo.factory.LockInfoHandleFactory;
import com.ticketflow.redisson.lockinfo.impl.ServiceLockInfoHandle;
import com.ticketflow.redisson.servicelock.aspect.ServiceLockAspect;
import com.ticketflow.redisson.servicelock.factory.ServiceLockFactory;
import com.ticketflow.redisson.util.ServiceLockTool;
import io.micrometer.core.instrument.MeterRegistry;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.ObjectProvider;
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

    /**
     * 锁切面。MeterRegistry 用 ObjectProvider 注入：锁框架被所有服务共用，
     * 而个别服务/测试上下文可能没有 actuator，缺了它不能让整个容器起不来。
     */
    @Bean
    public ServiceLockAspect serviceLockAspect(LockInfoHandleFactory lockInfoHandleFactory,
                                               ServiceLockFactory serviceLockFactory,
                                               ObjectProvider<MeterRegistry> meterRegistryProvider) {
        return new ServiceLockAspect(lockInfoHandleFactory, serviceLockFactory, meterRegistryProvider);
    }

    @Bean
    public ServiceLockTool serviceLockUtil(LockInfoHandleFactory lockInfoHandleFactory, ServiceLockFactory serviceLockFactory) {
        return new ServiceLockTool(lockInfoHandleFactory, serviceLockFactory);
    }
}