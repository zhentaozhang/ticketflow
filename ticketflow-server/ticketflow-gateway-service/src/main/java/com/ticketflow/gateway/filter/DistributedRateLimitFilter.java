package com.ticketflow.gateway.filter;

import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.gateway.ratelimit.RateLimiterProperty;
import com.ticketflow.gateway.ratelimit.RouteRateLimitProperties;
import com.ticketflow.redis.RedisCache;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scripting.support.ResourceScriptSource;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Redis 令牌桶全局限流（默认关闭，{@code rate.distributed.enabled=true} 才注册）。
 * <p>
 * 解决 {@code RateLimiter} 单机 Semaphore 的「阈值随副本数放大」问题：所有网关副本
 * 共用一个 Redis key，全局稳态 QPS 与突发上限由 {@code rate.distributed.qps/burst} 决定。
 * <p>
 * 设计约束：
 * - 只用一个 key（单 slot），兼容 Redis Cluster 多 key Lua 跨 slot 的限制；
 * - Redis 调用走 {@link Schedulers#boundedElastic()}，绝不在 WebFlux 事件循环上阻塞；
 * - Redis 故障 / 脚本异常一律 fail-open：此时单机 Semaphore 仍在兜底，
 *   若 fail-closed 会让 Redis 抖动直接演变成网关整体不可用；
 * - 拒绝时抛 TicketFlowFrameException，由 GatewayDefaultExceptionHandler 转业务码 513，
 *   与现有限流响应口径一致；
 * - 本过滤器是「加法」，enabled=false 时 Bean 根本不注册，现有链路零改动。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "rate.distributed", name = "enabled", havingValue = "true")
public final class DistributedRateLimitFilter implements GlobalFilter, Ordered {

    private static final long RESULT_ALLOWED = 1L;
    private static final long RESULT_REJECTED = 0L;
    private static final long RESULT_FALLBACK = -2L;
    private static final long RESULT_INVALID_ARGS = -1L;
    /** fail-open 告警的最小间隔：Redis 持续故障时避免每请求刷日志。 */
    private static final long WARN_INTERVAL_MS = 5000L;
    private static final String COUNTER_NAME = "ticketflow_gateway_distributed_rate_limit_total";
    private static final String ROUTE_COUNTER_NAME =
            "ticketflow_gateway_distributed_rate_limit_route_total";

    private final RedisCache redisCache;
    private final DefaultRedisScript<Long> script;
    private final String bucketKey;
    private final int replenishRate;
    private final int burstCapacity;
    private final List<RouteBucket> routeBuckets;

    private final Counter allowedCounter;
    private final Counter rejectedCounter;
    private final Counter fallbackCounter;
    private final MeterRegistry meterRegistry;
    private final AtomicLong lastWarnMs = new AtomicLong();

    public DistributedRateLimitFilter(RedisCache redisCache, RateLimiterProperty property,
                                      RouteRateLimitProperties routeProperties,
                                      MeterRegistry meterRegistry) {
        this.redisCache = redisCache;
        int qps = property.getDistributedQps() == null ? 0 : property.getDistributedQps();
        int burst = property.getDistributedBurst() == null ? 0 : property.getDistributedBurst();
        if (qps <= 0) {
            throw new IllegalStateException("启用分布式限流时 rate.distributed.qps 必须为正数");
        }
        this.replenishRate = qps;
        this.burstCapacity = Math.max(qps, burst);
        String configuredKey = property.getDistributedKey();
        this.bucketKey = (configuredKey == null || configuredKey.trim().isEmpty())
                ? "ticketflow:gateway:distributed-rate-limit" : configuredKey.trim();
        this.routeBuckets = buildRouteBuckets(routeProperties);
        this.script = new DefaultRedisScript<>();
        this.script.setScriptSource(new ResourceScriptSource(
                new ClassPathResource("lua/distributedRateLimit.lua")));
        this.script.setResultType(Long.class);
        this.allowedCounter = counter(meterRegistry, "allowed");
        this.rejectedCounter = counter(meterRegistry, "rejected");
        this.fallbackCounter = counter(meterRegistry, "fallback");
        this.meterRegistry = meterRegistry;
        log.info("[distributed-rate-limit] enabled: qps={}, burst={}, key={}, routes={}",
                replenishRate, burstCapacity, bucketKey, routeBuckets.size());
    }

    /**
     * 分布式限流判定：跳过 {@code /actuator}；超限抛业务码 513，Redis 异常时 fail-open 放行。
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String path = exchange.getRequest().getPath().value();
        // 探活接口不限流，避免健康检查被误杀
        if (path.startsWith("/actuator")) {
            return chain.filter(exchange);
        }
        RouteBucket routeBucket = findRouteBucket(path);
        return decide(routeBucket).flatMap(result -> {
            if (result == RESULT_REJECTED) {
                rejectedCounter.increment();
                if (routeBucket != null) {
                    routeCounter("rejected", routeBucket.name).increment();
                    log.debug("[distributed-rate-limit] route rejected path={}, key={}",
                            path, routeBucket.key);
                }
                return Mono.error(new TicketFlowFrameException(
                        BaseCode.OPERATION_IS_TOO_FREQUENT_PLEASE_TRY_AGAIN_LATER));
            }
            if (result == RESULT_ALLOWED) {
                allowedCounter.increment();
                if (routeBucket != null) {
                    routeCounter("allowed", routeBucket.name).increment();
                }
            } else {
                fallbackCounter.increment();
            }
            return chain.filter(exchange);
        });
    }

    /**
     * 只对「取判定结果」这一段做 fail-open；下游 chain 的异常不会被这里的 onErrorResume 吞掉，
     * 也不会出现 Redis 失败时重复执行整条过滤链的情况。
     */
    private Mono<Long> decide(RouteBucket routeBucket) {
        return Mono.fromCallable(() -> tryAcquire(routeBucket))
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorResume(Exception.class, ex -> {
                    warnFailOpen("Redis 限流判定失败，本次放行", ex);
                    return Mono.just(RESULT_FALLBACK);
                });
    }

    private Long tryAcquire(RouteBucket routeBucket) {
        // ARGV 是 Lua 的三元组位置协议：nowMs、requested，之后每 3 个一组
        // (bucketName, replenishRate, burstCapacity)，第一组恒为 "global" 全局桶。
        List<String> args = new ArrayList<>(8);
        args.add(String.valueOf(System.currentTimeMillis()));
        args.add("1");
        args.add("global");
        args.add(String.valueOf(replenishRate));
        args.add(String.valueOf(burstCapacity));
        if (routeBucket != null) {
            args.add(routeBucket.name);
            args.add(String.valueOf(routeBucket.replenishRate));
            args.add(String.valueOf(routeBucket.burstCapacity));
        }
        Object raw = redisCache.executeScript(script, Collections.singletonList(bucketKey),
                args.toArray());
        if (!(raw instanceof Number)) {
            warnFailOpen("Redis 限流脚本返回非数值结果：" + raw, null);
            return RESULT_FALLBACK;
        }
        long result = ((Number) raw).longValue();
        if (result == RESULT_INVALID_ARGS) {
            warnFailOpen("Redis 限流脚本参数非法，检查 qps/burst 配置", null);
            return RESULT_FALLBACK;
        }
        if (result != RESULT_ALLOWED && result != RESULT_REJECTED) {
            warnFailOpen("Redis 限流脚本返回未知结果：" + result, null);
            return RESULT_FALLBACK;
        }
        return result;
    }

    private RouteBucket findRouteBucket(String path) {
        for (RouteBucket routeBucket : routeBuckets) {
            if (path.startsWith(routeBucket.prefix)) {
                return routeBucket;
            }
        }
        return null;
    }

    /**
     * 把配置编译成路由桶，并按前缀长度<b>降序</b>排列：匹配时取第一个命中的，
     * 从而"更具体的路径前缀优先于更宽泛的前缀"。
     * <p>
     * qps 非正数直接抛异常终止启动，而不是跳过该条：限流规则写错时宁可起不来，
     * 也不要静默变成不限流。
     */
    private List<RouteBucket> buildRouteBuckets(RouteRateLimitProperties routeProperties) {
        if (routeProperties == null || !routeProperties.isEnabled()
                || routeProperties.getLimits() == null || routeProperties.getLimits().isEmpty()) {
            return List.of();
        }
        return routeProperties.getLimits().stream()
                .filter(limit -> limit.getPrefix() != null && !limit.getPrefix().isBlank())
                .map(limit -> {
                    if (limit.getQps() == null || limit.getQps() <= 0) {
                        throw new IllegalStateException(
                                "路由限流 qps 必须为正数: " + limit.getPrefix());
                    }
                    int routeBurst = limit.getBurst() == null
                            ? limit.getQps() : Math.max(limit.getQps(), limit.getBurst());
                    String keySuffix = limit.getKey() == null || limit.getKey().isBlank()
                            ? "route:" + limit.getPrefix() : limit.getKey().trim();
                    return new RouteBucket(limit.getPrefix().trim(), keySuffix,
                            limit.getQps(), routeBurst);
                })
                .sorted(Comparator.comparingInt((RouteBucket bucket) -> bucket.prefix.length()).reversed())
                .toList();
    }

    private static final class RouteBucket {

        private final String prefix;
        private final String name;
        private final String key;
        private final int replenishRate;
        private final int burstCapacity;

        private RouteBucket(String prefix, String name, int replenishRate, int burstCapacity) {
            this.prefix = prefix;
            this.name = name;
            this.key = "tokens:" + name;
            this.replenishRate = replenishRate;
            this.burstCapacity = burstCapacity;
        }
    }

    /** Redis 抖动期间按 5 秒节流告警，避免高 QPS 下刷爆日志。 */
    private void warnFailOpen(String message, Exception ex) {
        long now = System.currentTimeMillis();
        long last = lastWarnMs.get();
        if (now - last > WARN_INTERVAL_MS && lastWarnMs.compareAndSet(last, now)) {
            if (ex == null) {
                log.warn("[distributed-rate-limit] {}，本次 fail-open 放行", message);
            } else {
                log.warn("[distributed-rate-limit] {}，本次 fail-open 放行", message, ex);
            }
        }
    }

    private static Counter counter(MeterRegistry registry, String result) {
        return Counter.builder(COUNTER_NAME)
                .description("网关 Redis 分布式限流判定次数")
                .tag("result", result)
                .register(registry);
    }

    private Counter routeCounter(String result, String route) {
        return Counter.builder(ROUTE_COUNTER_NAME)
                .description("网关按路由分布式限流判定次数")
                .tag("result", result)
                .tag("route", route)
                .register(meterRegistry);
    }

    @Override
    /**
     * 过滤器顺序：-3，先于身份校验，避免被限流的请求仍执行渠道查询与 token 校验。
     */
    public int getOrder() {
        // RequestValidationFilter 是 -2；本过滤器需要先于它判定，避免被限流的请求
        // 仍然执行 RSA 验签 / 渠道查询 / Token 校验等昂贵逻辑。
        return -3;
    }
}
