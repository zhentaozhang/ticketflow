package com.ticketflow.gateway.filter;

import com.ticketflow.util.StringUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

/**
 * 管理端最小 RBAC。
 * <p>
 * 只认一个事实：管理端请求必须带 {@code X-Admin-Token}，且与服务端配置一致。
 * 未配置令牌时整段管理接口关闭（fail-closed）——宁可管理端不可用，也不能默认放行。
 * <p>
 * 与 {@link InternalAccessFilter} 分工：内部接口按"服务间调用"封死，管理端按"管理员角色"放行，
 * 两条链路互不复用令牌，泄露其一的爆炸半径可控。
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public class AdminAccessFilter implements WebFilter {

    private static final String ADMIN_TOKEN_HEADER = "X-Admin-Token";

    /**
     * 需要管理员角色的下游路径前缀（已剥离 /ticketflow/{service}）。
     */
    static final List<String> ADMIN_PATH_PREFIXES = List.of(
            "/program/admin/",
            "/order/refund/audit"
    );

    private final String adminToken;

    public AdminAccessFilter(@Value("${ticketflow.admin.token:}") String adminToken) {
        this.adminToken = adminToken;
    }

    /**
     * 管理端路径校验 {@code X-Admin-Token}（常量时间比较）；未配置或校验失败统一返回 404。
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String path = exchange.getRequest().getPath().value();
        String downstreamPath = InternalAccessFilter.toDownstreamPath(InternalAccessFilter.canonicalize(path));
        if (!requiresAdmin(downstreamPath)) {
            return chain.filter(exchange);
        }
        String provided = exchange.getRequest().getHeaders().getFirst(ADMIN_TOKEN_HEADER);
        // 定长时间比较：与 InternalTokenFilter 口径一致，避免按字节短路泄露令牌前缀
        if (StringUtil.isNotEmpty(adminToken) && StringUtil.isNotEmpty(provided)
                && MessageDigest.isEqual(adminToken.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8))) {
            return chain.filter(exchange);
        }
        log.warn("管理端令牌校验失败 path={} remote={}", path, exchange.getRequest().getRemoteAddress());
        // 返回 404 而非 403，不向未授权请求暴露管理端接口存在
        exchange.getResponse().setStatusCode(HttpStatus.NOT_FOUND);
        return exchange.getResponse().setComplete();
    }

    private boolean requiresAdmin(String downstreamPath) {
        if (StringUtil.isEmpty(downstreamPath)) {
            return false;
        }
        for (String prefix : ADMIN_PATH_PREFIXES) {
            if (downstreamPath.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}