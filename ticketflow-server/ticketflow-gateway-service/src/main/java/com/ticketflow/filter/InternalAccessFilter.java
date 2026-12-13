package com.ticketflow.filter;

import com.ticketflow.constant.Constant;
import com.ticketflow.util.PathCanonicalizer;
import com.ticketflow.util.StringUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.util.List;

/**
 * 网关「内部接口封口」过滤器（WebFilter，先于所有 GatewayFilter 执行）。
 * <p>
 * 做两件事：
 * 1) 显式封禁只允许服务间调用的路径前缀，外部请求一律 404，让「能访问网关」不再等于
 *    能调用 {@code /program/interior/**}（改库存/锁座）、{@code /program/record/task/**}（改对账记录）、
 *    {@code /channel/data/**}（渠道私钥）与 {@code /message/record/**}；
 * 2) 给所有转发到下游的请求注入内部令牌 {@link Constant#INTERNAL_TOKEN}，覆盖客户端自带值，
 *    配合下游 InternalTokenFilter 形成「网关之外无入口」的闭环。
 * <p>
 * 路径匹配说明：网关路由带 {@code StripPrefix=2}，形如 {@code /ticketflow/program/program/interior/x}
 * 在剥掉服务前缀后等价于 {@code /program/interior/x}，因此先还原下游视角的路径再比对，
 * 避免攻击者用不同前缀拼出同一内部接口。
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public final class InternalAccessFilter implements WebFilter {

    /** 网关对外路由前缀，与 application-pro.yml 中各路由 predicate 一致 */
    private static final String SERVICE_PATH_PREFIX = "/ticketflow/";

    /**
     * 只允许服务间调用的下游路径前缀（已剥离 /ticketflow/{service} 前缀）。
     * <p>
     * {@code /order/reconciliation/}：订单对账是运维接口，既不面向登录用户，也不该被公网触发——
     * {@code /reconciliation/task} 会按节目扫描订单做对账，匿名反复调用等于把数据库当压测靶子。
     * 该前缀不属于登录用户接口，也不能依赖下游鉴权兜底，统一在网关封死。
     */
    private static final List<String> INTERNAL_PATH_PREFIXES = List.of(
            "/program/interior/",
            "/program/record/task/",
            "/channel/data/",
            "/message/record/",
            // customize-service 的消费/生产记录写接口：这三个路径（含 insert/update）都能改「消费成功」状态，
            // 是对账证据链的写入口。只封 /message/record/ 会漏掉它们——匿名请求即可把任意 messageId
            // 伪造成已消费，绕过整个对账体系。
            "/message/consumer/record/",
            "/message/producer/record/",
            "/order/reconciliation/",
            "/order/account/order/count",
            // 孤儿锁座回收的存在性查询：只给 program-service 内部用，外部调用等于把订单表当探测靶子
            "/order/interior/",
            "/user/get/user/ticket/list"
    );


    /** 占位符令牌：与下游 InternalTokenFilter 的 fail-fast 口径保持一致。 */
    private static final java.util.Set<String> PLACEHOLDER_TOKENS = java.util.Set.of(
            "REPLACE_ME", "CHANGE_ME", "TODO", "PLACEHOLDER");

    /** 网关自身 actuator 仅开放探活与指标，其余（env/beans/heapdump/configprops...）一律 404 */
    private static final List<String> ACTUATOR_ALLOWED_PREFIXES = List.of(
            "/actuator/health",
            "/actuator/info",
            "/actuator/prometheus"
    );

    private final String internalToken;

    public InternalAccessFilter(@Value("${ticketflow.internal.token:}") String internalToken) {
        // 网关是唯一会注入内部令牌的地方：令牌为空时网关自己仍能正常启动、探活也通过，
        // 但所有下游 InternalTokenFilter 都是 fail-closed 的 —— 表现成「网关健康、业务全 403」，
        // 排障方向会完全跑偏。这里直接让启动失败，把运行期故障提前成启动期失败。
        if (StringUtil.isEmpty(internalToken) || PLACEHOLDER_TOKENS.contains(internalToken.trim())) {
            throw new IllegalStateException(
                    "ticketflow.internal.token 未配置或仍是占位符，网关无法向下游注入内部令牌；"
                            + "请通过环境变量 INTERNAL_TOKEN 注入真实值");
        }
        this.internalToken = internalToken;
    }

    @Override
    public Mono<Void> filter(final ServerWebExchange exchange, final WebFilterChain chain) {
        String path = exchange.getRequest().getPath().value();
        if (isBlocked(path)) {
            log.warn("网关拦截内部接口直连 path={} remote={}", path,
                    exchange.getRequest().getRemoteAddress());
            exchange.getResponse().setStatusCode(HttpStatus.NOT_FOUND);
            return exchange.getResponse().setComplete();
        }
        // 先剥离客户端伪造的 internalToken，再注入服务端权威令牌
        ServerHttpRequest request = exchange.getRequest().mutate().headers(headers -> {
            headers.remove(Constant.INTERNAL_TOKEN);
            if (StringUtil.isNotEmpty(internalToken)) {
                headers.set(Constant.INTERNAL_TOKEN, internalToken);
            }
        }).build();
        return chain.filter(exchange.mutate().request(request).build());
    }

    private boolean isBlocked(final String path) {
        // 先做路径规范化：解码（含双重编码）、反斜杠归一、折叠重复斜杠、消解 . / .. 与 ;pathParam。
        // 否则 /ticketflow/program//program/interior/x、/ticketflow/program/%70rogram/interior/x
        // 这类写法能绕过这里的字符串前缀比对，而下游 StripPrefix 与容器解码后仍会命中内部接口。
        String canonical = canonicalize(path);
        if (canonical.startsWith("/actuator")) {
            for (String allowed : ACTUATOR_ALLOWED_PREFIXES) {
                if (canonical.startsWith(allowed)) {
                    return false;
                }
            }
            return true;
        }
        String downstreamPath = toDownstreamPath(canonical);
        for (String prefix : INTERNAL_PATH_PREFIXES) {
            if (matchesPrefix(downstreamPath, prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 前缀比对：{@code /program/interior} 与 {@code /program/interior/} 视为同一前缀。
     */
    private static boolean matchesPrefix(final String path, final String prefix) {
        if (path == null || prefix == null) {
            return false;
        }
        if (path.startsWith(prefix)) {
            return true;
        }
        return prefix.endsWith("/") && path.equals(prefix.substring(0, prefix.length() - 1));
    }

    /**
     * 把请求路径规范化为「下游框架最终看到的最简形式」，用于安全判定。
     * <p>
     * 处理顺序：最多两次 URL 解码（覆盖 {@code %2570} 这类双重编码）→ 反斜杠归一为斜杠 →
     * 去段内 {@code ;jsessionid=...} 路径参数 → 折叠 {@code //} → 消解 {@code .} 与 {@code ..}。
     * 非法百分号编码时保留原串继续处理，不做静默放行。
     */
    static String canonicalize(final String path) {
        return PathCanonicalizer.canonicalize(path);
    }

    /**
     * 把 {@code /ticketflow/{service}/{rest}} 还原成下游视角的 {@code /{rest}}。
     * 不含 {@code /ticketflow/} 前缀的路径原样返回（未走网关路由的路径不会被放行到内部接口）。
     */
    static String toDownstreamPath(final String path) {
        if (StringUtil.isEmpty(path) || !path.startsWith(SERVICE_PATH_PREFIX)) {
            return path;
        }
        int serviceEnd = path.indexOf('/', SERVICE_PATH_PREFIX.length());
        if (serviceEnd < 0) {
            return path;
        }
        return path.substring(serviceEnd);
    }
}
