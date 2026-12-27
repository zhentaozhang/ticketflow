package com.ticketflow.redisson.handler;

import lombok.AllArgsConstructor;
import org.redisson.api.RedissonClient;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Redisson 客户端封装——提供基本的 KV 读写操作。
 *
 * 内部持有 RedissonClient 实例，暴露 Bucket（set/get/cas）等方法
 */
@AllArgsConstructor
public class RedissonBucketClient {
    
    private final RedissonClient redissonClient;
    
    /**
     * 读取字符串值。
     *
     * @param key 缓存 key
     * @return 值；不存在返回 null
     */
    public String get(String key){
        return (String)redissonClient.getBucket(key).get();
    }
    
    /**
     * 写入字符串值并设置过期时间。
     *
     * @param key        缓存 key
     * @param value      值
     * @param timeToLive 过期时间
     * @param timeUnit   时间单位
     */
    public void set(String key,String value,long timeToLive, TimeUnit timeUnit){
        redissonClient.getBucket(key).set(value,getDuration(timeToLive,timeUnit));
    }
    
    /**
     * 将过期时间转换为 {@link Duration}。
     *
     * @param timeToLive 过期时间
     * @param timeUnit   时间单位
     * @return 对应的 Duration
     */
    public Duration getDuration(long timeToLive, TimeUnit timeUnit){
        return Duration.of(timeToLive, timeUnit.toChronoUnit());
    }
}
