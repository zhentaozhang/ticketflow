package com.ticketflow.order.service.idempotent;

import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * 轻量幂等执行器。
 * <p>
 * 语义：同一个 key 在 TTL 内只会成功执行一次。执行成功后才保留 done 标记；
 * 执行抛异常会立刻释放标记，让调用方可以重试。并发重复请求直接返回 {@code null}，
 * 由调用方按"已处理"处理（而不是再执行一次）。
 * <p>
 * 适用场景：退款申请、票核销这类"同一动作重复到达不能产生第二份副作用"的入口；
 * 订单/支付主链路继续使用 CAS，不整体替换，避免把已稳定的 CAS 语义带偏。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class IdempotentExecutor {

    private final RedisCache redisCache;

    /**
     * @return true = 本次真正执行；false = 已有重复请求在执行或已完成
     */
    public boolean runOnce(String scene, String businessKey, long ttlSeconds, Runnable action) {
        RedisKeyBuild key = RedisKeyBuild.createRedisKey(RedisKeyManage.IDEMPOTENT_KEY, scene, businessKey);
        Boolean acquired = redisCache.setIfAbsent(key, "1", Math.max(1, ttlSeconds), TimeUnit.SECONDS);
        if (!Boolean.TRUE.equals(acquired)) {
            log.info("幂等命中，跳过重复执行 scene : {} businessKey : {}", scene, businessKey);
            return false;
        }
        try {
            action.run();
            return true;
        } catch (RuntimeException e) {
            // 失败必须释放：否则一次瞬时故障会让这个业务键在 TTL 内永久不可重试
            redisCache.del(key);
            throw e;
        }
    }

    /**
     * 带返回值的幂等执行：抢到幂等键才执行 action；重复请求返回 null。
     * <p>
     * 执行抛异常时删除幂等键，允许同一业务键重试。
     *
     * @param scene       场景名（幂等键前缀）
     * @param businessKey 业务键
     * @param ttlSeconds  幂等窗口（秒），最小 1
     * @param action      实际动作
     * @param <T>         返回值类型
     * @return 执行结果；重复请求返回 null
     */
    public <T> T callOnce(String scene, String businessKey, long ttlSeconds, Supplier<T> action) {
        RedisKeyBuild key = RedisKeyBuild.createRedisKey(RedisKeyManage.IDEMPOTENT_KEY, scene, businessKey);
        Boolean acquired = redisCache.setIfAbsent(key, "1", Math.max(1, ttlSeconds), TimeUnit.SECONDS);
        if (!Boolean.TRUE.equals(acquired)) {
            log.info("幂等命中，跳过重复执行 scene : {} businessKey : {}", scene, businessKey);
            return null;
        }
        try {
            return action.get();
        } catch (RuntimeException e) {
            redisCache.del(key);
            throw e;
        }
    }
}
