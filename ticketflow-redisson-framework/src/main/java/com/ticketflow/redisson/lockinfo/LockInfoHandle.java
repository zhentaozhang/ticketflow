package com.ticketflow.redisson.lockinfo;

import org.aspectj.lang.JoinPoint;

/**
 * 锁信息获取接口——由 @ServiceLock / @RepeatLimit 切面调用。
 *
 * getLockName(joinPoint, name, keys) 负责从注解参数和 SpEL 表达式
 * 中解析出实际的锁名，供切面后续加锁使用
 */
public interface LockInfoHandle {
    /**
     * 获取锁信息
     * @param joinPoint 切面
     * @param name 锁业务名
     * @param keys 锁的业务 key（SpEL 表达式）
     * @return 锁名
     */
    String getLockName(JoinPoint joinPoint, String name, String[] keys);
    
    /**
     * 拼装锁信息
     * @param name 锁业务名
     * @param keys 锁的业务 key
     * @return 锁名
     */
    String buildLockName(String name,String[] keys);
}