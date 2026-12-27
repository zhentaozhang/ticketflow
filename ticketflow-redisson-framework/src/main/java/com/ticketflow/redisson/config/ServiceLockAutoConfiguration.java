package com.ticketflow.redisson.config;

import com.ticketflow.redisson.constant.LockInfoHandleType;
import com.ticketflow.redisson.lock.ManageLocker;
import com.ticketflow.redisson.lockinfo.LockInfoHandle;
import com.ticketflow.redisson.lockinfo.LockInfoHandleFactory;
import com.ticketflow.redisson.lockinfo.ServiceLockInfoHandle;
import com.ticketflow.redisson.lock.aspect.ServiceLockAspect;
import com.ticketflow.redisson.lock.ServiceLockFactory;
import com.ticketflow.redisson.util.ServiceLockTool;
import io.micrometer.core.instrument.MeterRegistry;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;

/**
 * 分布式锁自动配置——注册 ManageLocker / ServiceLockFactory / ServiceLockAspect / ServiceLockTool。
 * <p>
 * 按 LockInfoHandleType.SERVICE_LOCK 注册 ServiceLockInfoHandle 到 LockInfoHandleFactory
 */
public class ServiceLockAutoConfiguration {

    @Bean(LockInfoHandleType.SERVICE_LOCK)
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
     *
     * @param lockInfoHandleFactory   锁信息处理器工厂
     * @param serviceLockFactory      锁工厂
     * @param meterRegistryProvider   指标注册表提供者（可选）
     * @return 锁切面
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