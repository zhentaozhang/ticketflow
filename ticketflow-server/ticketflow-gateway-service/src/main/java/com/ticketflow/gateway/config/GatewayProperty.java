package com.ticketflow.gateway.config;

import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Gateway 核心配置，通过 @Value 绑定 application.yml 中的属性。
 *
 *   checkTokenPaths  — 需要 token 校验的路径（默认包含订单/用户/购票人等核心接口）
 *   userIdPaths — 需要提取 userId 的路径（即使 token 非必需也会尝试解析）
 */
@Slf4j
@Data
@Component
public class GatewayProperty {

    /**
     * 需要登录态（token）的路径。
     * <p>
     * 逐个补充的原因：AntPathMatcher 的 {@code /**} 只匹配「零到多段」，{@code /**}{@code /order/pay}
     * 匹配不到 {@code /order/pay/check}（多出一段），所以子路径必须单独列出。漏列的直接后果是
     * 网关不校验 token，OrderController 里的 {@code BaseParameterHolder} 取不到 userId，业务代码
     * 只能回退到请求体里的 userId —— 攻击者填别人的 userId 即可越权读取。
     * <p>
     * 运维类接口（{@code /order/reconciliation/**}、{@code /order/delay/**}）不在此列，它们由
     * {@code InternalAccessFilter} 的外部访问拦截负责，不面向登录用户开放。
     */
    @Value("${check.token.paths:${skip.check.token.paths:/**/program/order/create/v2," +
            "/**/program/waiting-room/enter,/**/program/waiting-room/poll," +
            "/**/order/waitlist/create,/**/order/waitlist/cancel,/**/order/waitlist/list," +
            "/**/ticket/user/add,/**/ticket/user/delete,/**/ticket/user/list,/**/user/authentication," +
            "/**/user/get/id,/**/user/logout,/**/user/update,/**/user/update/email,/**/user/update/mobile,/**/user/update/password," +
            "/**/order/cancel,/**/order/pay,/**/order/select/list,/**/order/get," +
            // 注意：/order/account/order/count 不在这里 —— 它是内部接口，由 InternalAccessFilter
            // 直接 404，网关根本不会走到 token 校验。放在这里只会变成"永远不可达"的死配置。
            "/**/order/pay/check,/**/order/get/cache," +
            "/**/order/refund/apply,/**/order/refund/list,/**/order/ticket/list,/**/order/ticket/verify}}")
    private String[] checkTokenPaths;

    @Value("${userId.paths:/**/program/detail}")
    private String[] userIdPaths;
}