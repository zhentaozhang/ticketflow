package com.ticketflow.redisson.config;

import com.ticketflow.redisson.handler.RedissonBucketClient;
import com.ticketflow.redisson.lock.LocalLockCache;
import com.ticketflow.redisson.lockinfo.LockInfoHandle;
import com.ticketflow.redisson.lockinfo.LockInfoHandleFactory;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.redisson.spring.starter.RedissonAutoConfiguration;
import org.redisson.spring.starter.RedissonAutoConfigurationV2;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Redisson 通用自动配置——按自定义线程池参数创建 RedissonClient。
 *
 * 覆盖 RedissonAutoConfiguration 的默认配置，
 * 注册 RedissonBucketClient / LocalLockCache / LockInfoHandleFactory
 */
@AutoConfigureBefore(value = {RedissonAutoConfigurationV2.class, RedissonAutoConfiguration.class})
@EnableConfigurationProperties(RedissonBaseProperties.class)
public class RedissonCommonAutoConfiguration {
    
    private final AtomicInteger executeTaskThreadCount = new AtomicInteger(1);
    
    @Bean
    public RedissonClient redissonClient(RedisProperties redisProperties, RedissonBaseProperties redissonBaseProperties){
        Config config = new Config();
        String prefix = "redis://";
        if (Objects.nonNull(redisProperties.getSsl()) && redisProperties.getSsl().isEnabled()) {
            prefix = "rediss://";
        }
        config.useSingleServer()
                .setAddress(prefix + redisProperties.getHost() + ":" + redisProperties.getPort())
                .setConnectTimeout(1000)
                .setDatabase(redisProperties.getDatabase())
                .setPassword(redisProperties.getPassword());
        config.setThreads(redissonBaseProperties.getThreads());
        config.setNettyThreads(redissonBaseProperties.getNettyThreads());
        if (Objects.nonNull(redissonBaseProperties.getCorePoolSize()) && 
                Objects.nonNull(redissonBaseProperties.getMaximumPoolSize())) {
            ThreadPoolExecutor threadPoolExecutor = new ThreadPoolExecutor(
                    redissonBaseProperties.getCorePoolSize(),
                    redissonBaseProperties.getMaximumPoolSize(),
                    redissonBaseProperties.getKeepAliveTime(),
                    redissonBaseProperties.getUnit(),
                    new LinkedBlockingQueue<>(redissonBaseProperties.getWorkQueueSize()),
                    r -> {
                        Thread t = new Thread(Thread.currentThread().getThreadGroup(), r,
                                "redisson-thread-" + executeTaskThreadCount.getAndIncrement());
                        t.setDaemon(true);
                        return t;
                    },
                    // 有界队列 + 默认 AbortPolicy 在饱和时会抛 RejectedExecutionException，
                    // 让 Redisson 的异步命令回调丢失/异常。CallerRunsPolicy 在调用线程执行，不丢回调。
                    new ThreadPoolExecutor.CallerRunsPolicy());
            config.setExecutor(threadPoolExecutor);
        }
        return Redisson.create(config);
    }
    
    @Bean
    public RedissonBucketClient redissonDataHandle(RedissonClient redissonClient){
        return new RedissonBucketClient(redissonClient);
    }
    
    @Bean
    public LocalLockCache localLockCache(){
        return new LocalLockCache();
    }
    
    @Bean
    public LockInfoHandleFactory lockInfoHandleFactory(Map<String, LockInfoHandle> lockInfoHandles){
        return new LockInfoHandleFactory(lockInfoHandles);
    }
}
