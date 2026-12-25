package com.ticketflow.gateway.config;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.util.AntPathMatcher;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 校验 {@link GatewayProperty} 里 {@code check.token.paths} 的<b>默认值</b>是否覆盖全部面向登录用户的订单接口。
 * <p>
 * 用一个最小 ApplicationContext 触发真实的 {@code @Value} 占位符解析，而不是在测试里手抄一份路径列表——
 * 手抄的列表不会随代码漂移，也就发现不了「加了一个接口忘了加 token 校验」这种漏配。
 * <p>
 * 为什么必须逐条列出：{@code AntPathMatcher} 的 {@code /**}{@code /order/pay} 匹配不到
 * {@code /order/pay/check}（多一段），因此子路径漏配时网关根本不校验 token，下游只能回退到请求体里的
 * userId，形成水平越权。
 */
class GatewayPropertyDefaultTest {

    @Test
    void defaultCheckTokenPathsMustCoverAllUserFacingOrderEndpoints() {
        GatewayProperty property = loadWithDefaults();
        AntPathMatcher matcher = new AntPathMatcher();

        String[] mustRequireToken = {
                "/ticketflow/order/order/cancel",
                "/ticketflow/order/order/pay",
                "/ticketflow/order/order/select/list",
                "/ticketflow/order/order/get",
                // 以下四条是必须收录的路径（漏配即绕过鉴权）
                "/ticketflow/order/order/pay/check",
                "/ticketflow/order/order/get/cache",
                "/ticketflow/order/order/refund/apply",
                "/ticketflow/order/order/refund/list",
                "/ticketflow/order/order/ticket/list",
                "/ticketflow/order/order/ticket/verify",
        };
        for (String path : mustRequireToken) {
            assertTrue(matchesAny(property.getCheckTokenPaths(), matcher, path),
                    "默认 check.token.paths 必须覆盖 " + path + "，否则该接口在无登录态下可被调用");
        }
    }

    @Test
    void opsEndpointsShouldNotBeInTokenPathsBecauseTheyAreBlockedAsInternal() {
        GatewayProperty property = loadWithDefaults();
        AntPathMatcher matcher = new AntPathMatcher();

        // 运维接口不面向登录用户：它们由 InternalAccessFilter 直接 404 拦截外部访问。
        // 若把这里配成需要 token，反而会让人误以为「带 token 就能调」。
        String[] opsOnly = {
                "/ticketflow/order/order/reconciliation/task",
                // 内部接口：网关在 InternalAccessFilter 里直接 404，永远走不到 token 校验。
                // 把它写进 token 路径只会变成"永远不可达"的死配置，反而掩盖了"它其实是内部接口"这件事。
                "/ticketflow/order/order/account/order/count",
        };
        for (String path : opsOnly) {
            assertFalse(matchesAny(property.getCheckTokenPaths(), matcher, path),
                    "运维接口 " + path + " 不应混进 token 路径，应由 InternalAccessFilter 拦截");
        }
    }

    private static boolean matchesAny(final String[] patterns, final AntPathMatcher matcher, final String path) {
        for (String pattern : patterns) {
            if (matcher.match(pattern, path)) {
                return true;
            }
        }
        return false;
    }

    private static GatewayProperty loadWithDefaults() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(PropertySourcesPlaceholderConfigurer.class);
            context.register(GatewayProperty.class);
            context.refresh();
            return context.getBean(GatewayProperty.class);
        }
    }
}