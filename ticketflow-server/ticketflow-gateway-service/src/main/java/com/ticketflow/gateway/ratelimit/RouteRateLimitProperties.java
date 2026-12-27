package com.ticketflow.gateway.ratelimit;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 网关按路由限流配置。
 * <p>
 * 每个前缀使用独立 Redis 令牌桶，和全局限流串联执行：先消耗全局桶，再消耗命中路由桶。
 * 路由桶只用一个 key，仍兼容 Redis Cluster；最长前缀优先，便于给高风险接口单独收紧。
 */
@Data
@Component
@ConfigurationProperties(prefix = "rate.distributed.routes")
public class RouteRateLimitProperties {

    /**
     * 关闭后所有请求只走全局限流。
     */
    private boolean enabled = true;

    /**
     * 路由前缀规则，按前缀长度降序匹配。
     */
    private List<RouteLimit> limits = new ArrayList<>();

    /**
     * 单条路由限流规则。
     */
    @Data
    public static class RouteLimit {

        /**
         * 网关视角的请求路径前缀，例如 {@code /ticketflow/order/}。
         */
        private String prefix;

        /**
         * 该路由允许的稳态 QPS。
         */
        private Integer qps;

        /**
         * 该路由允许的瞬时突发量。
         */
        private Integer burst;

        /**
         * 可选的 Redis key 后缀；为空时按前缀生成。
         */
        private String key;
    }
}
