package com.ticketflow.feign;

import com.ticketflow.threadlocal.BaseParameterHolder;
import com.ticketflow.util.StringUtil;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import jakarta.servlet.http.HttpServletRequest;

import static com.ticketflow.constant.Constant.CODE;
import static com.ticketflow.constant.Constant.INTERNAL_TOKEN;

/**
 * Feign 请求拦截器：跨服务调用时自动透传业务上下文参数。
 * <p>
 * 参数来源：
 * code — 从当前 ServletRequest header 读取
 * internalToken — 服务端配置（ticketflow.internal.token），与请求线程无关，定时任务/异步线程同样携带
 * <p>
 * <b>刻意不透传 userId</b>：下游 {@code BaseParameterFilter} 会把该 header 无条件写进 ThreadLocal，
 * 而 {@code RequestIdentity.resolveUserId} 是「上下文身份优先、入参仅作 fallback」。
 * 一旦透传，任何「代表用户 A 发起、payload 却指向用户 B」的内部调用都会被静默改判成 A，
 * 且不经任何 token 校验；而 requireUserId() 的调用点全部是网关进来的用户接口
 * （UserController / TicketController / OrderRefundApplyService / ProgramOrderController），
 * 服务间调用并不需要它。主体身份必须由 DTO 显式传，不要靠 header 隐式传播。
 * <p>
 * 说明：链路追踪上下文（W3C traceparent）由 OpenTelemetry Java Agent 自动注入/透传，不在此处理。
 */
@Slf4j
@AllArgsConstructor
public class FeignRequestInterceptor implements RequestInterceptor {

    /** 内部令牌：下游服务的 InternalTokenFilter 只放行带该头的调用，服务间 Feign 必须自带 */
    private final String internalToken;

    @Override
    public void apply(RequestTemplate template) {
        if (StringUtil.isNotEmpty(internalToken)) {
            template.header(INTERNAL_TOKEN, internalToken);
        }
        try {
            String code = null;
            RequestAttributes ra = RequestContextHolder.getRequestAttributes();
            if (ra instanceof ServletRequestAttributes sra) {
                code = sra.getRequest().getHeader(CODE);
            }
            if (StringUtil.isEmpty(code)) {
                code = BaseParameterHolder.getParameter(CODE);
            }
            if (StringUtil.isNotEmpty(code)) {
                template.header(CODE, code);
            }
        } catch (Exception e) {
            log.error("FeignRequestInterceptor apply error", e);
        }
    }
}