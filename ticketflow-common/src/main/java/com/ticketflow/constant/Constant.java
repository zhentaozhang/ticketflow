package com.ticketflow.constant;

/**
 * 全局常量定义。
 * <p>
 * 关键常量说明：
 * USER_ID / CODE                 — 链路传播中的业务 Header 名
 * SPRING_INJECT_PREFIX_DISTINCTION_NAME — Feign 服务名的动态前缀占位符
 * <p>
 * 说明：链路追踪上下文（trace_id/span_id）不再自研 Header 透传，
 * 统一由 OpenTelemetry Java Agent 按 W3C Trace Context 标准注入 MDC。
 */
public class Constant {

    public static final String CODE = "code";

    public static final String USER_ID = "userId";

    /**
     * 内部服务间调用的令牌 Header 名。
     * 服务间调用必须携带该令牌，否则下游 InternalTokenFilter 直接拒绝。
     */
    public static final String INTERNAL_TOKEN = "internalToken";

    public static final String GLIDE_LINE = "_";

    public static final String ALIPAY_NOTIFY_SUCCESS_RESULT = "success";

    public static final String ALIPAY_NOTIFY_FAILURE_RESULT = "failure";

    public static final String PREFIX_DISTINCTION_NAME = "prefix.distinction.name";

    public static final String DEFAULT_PREFIX_DISTINCTION_NAME = "ticketflow";

    public static final String SPRING_INJECT_PREFIX_DISTINCTION_NAME = "${" + PREFIX_DISTINCTION_NAME + ":" + DEFAULT_PREFIX_DISTINCTION_NAME + "}";

}
