package com.ticketflow.gateway.ratelimit;

import lombok.Data;
import org.springframework.beans.factory.annotation.Value;

/**
 * 限流器配置属性。
 * <p>
 * 两组互不影响：
 * 1) {@code rate.switch / rate.permits}：单机 Semaphore 在途并发闸（每副本独立，
 *    全局上限 = permits × 副本数），见 {@link RateLimiter}；
 * 2) {@code rate.distributed.*}：Redis 令牌桶全局 QPS 闸，默认关闭，
 *    见 DistributedRateLimitFilter。开启后两层同时生效（纵深防护），
 *    全局阈值不再随副本数放大。
 */
@Data
public class RateLimiterProperty {

    @Value("${rate.switch:false}")
    private Boolean rateSwitch;

    @Value("${rate.permits:200}")
    private Integer ratePermits;

    /** 是否启用 Redis 分布式限流；默认关闭，需按压测基线校准 qps/burst 后再开。 */
    @Value("${rate.distributed.enabled:false}")
    private Boolean distributedEnabled;

    /** 全局令牌补充速率（令牌/秒），即稳态 QPS 上限。 */
    @Value("${rate.distributed.qps:1000}")
    private Integer distributedQps;

    /** 桶容量，允许的最大瞬时突发量；会按 max(qps, burst) 兜底。 */
    @Value("${rate.distributed.burst:2000}")
    private Integer distributedBurst;

    /** 全局共享的桶 key（单 key，兼容 Redis Cluster）。 */
    @Value("${rate.distributed.key:ticketflow:gateway:distributed-rate-limit}")
    private String distributedKey;
}
