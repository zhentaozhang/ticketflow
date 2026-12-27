package com.ticketflow.redisson.lockinfo;

import java.util.Map;

/**
 * 锁信息处理器工厂——按类型名从注入的处理器 Map 获取对应的 LockInfoHandle。
 * <p>
 * 相当于一个简易 SPI：不同场景注册不同名称的 Bean，
 * LockInfoHandleType.SERVICE_LOCK          → ServiceLockInfoHandle（@ServiceLock 用）
 * LockInfoHandleType.REPEAT_EXECUTE_LIMIT  → RepeatLimitLockInfoHandle（@RepeatLimit 用）
 * <p>
 * 两个 Handle 使用不同的锁名前缀，防止锁名冲突。
 * Spring 自动收集所有 LockInfoHandle Bean（key 为 Bean 名，即 LockInfoHandleType 常量值），
 * 无需感知 ApplicationContext。
 */
public class LockInfoHandleFactory {

    private final Map<String, LockInfoHandle> lockInfoHandles;

    public LockInfoHandleFactory(Map<String, LockInfoHandle> lockInfoHandles) {
        this.lockInfoHandles = Map.copyOf(lockInfoHandles);
    }

    /**
     * 按类型名获取锁信息处理器。
     *
     * @param lockInfoType 处理器类型（LockInfoHandleType 常量值）
     * @return 对应的锁信息处理器
     * @throws IllegalArgumentException 该类型未注册处理器
     */
    public LockInfoHandle getLockInfoHandle(String lockInfoType) {
        LockInfoHandle handle = lockInfoHandles.get(lockInfoType);
        if (handle == null) {
            throw new IllegalArgumentException("未注册的锁信息处理器类型: " + lockInfoType);
        }
        return handle;
    }
}
