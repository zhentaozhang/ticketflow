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
import static com.ticketflow.constant.Constant.USER_ID;

/**
 * Feign 请求拦截器：跨服务调用时自动透传业务上下文参数。
 * <p>
 * 参数来源：
 * code — 从当前 ServletRequest header 读取
 * userId — 同上（写入口，下游 {@code BaseParameterFilter} 只认 header 里的 userId）
 * internalToken — 服务端配置（ticketflow.internal.token），与请求线程无关，定时任务/异步线程同样携带
 * <p>
 * 以前只透传 code 和 internalToken，不透传 userId：而下游 BaseParameterFilter 只从 header 读 userId，
 * {@code RequestIdentity.requireUserId()} 在缺失时直接抛 USER_NOT_LOGIN。
 * 结果是任何"经 Feign 进入、且调用 requireUserId()"的内部接口必然被误拒，排障时还会被当成登录态问题。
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
            RequestAttributes ra = RequestContextHolder.getRequestAttributes();
            HttpServletRequest request = ra instanceof ServletRequestAttributes sra ? sra.getRequest() : null;

            String code = request == null ? null : request.getHeader(CODE);
            if (StringUtil.isEmpty(code)) {
                code = BaseParameterHolder.getParameter(CODE);
            }
            if (StringUtil.isNotEmpty(code)) {
                template.header(CODE, code);
            }

            // userId 同样必须透传：下游只从 header 读身份，缺了它 requireUserId() 会 fail-closed
            String userId = request == null ? null : request.getHeader(USER_ID);
            if (StringUtil.isEmpty(userId)) {
                userId = BaseParameterHolder.getParameter(USER_ID);
            }
            if (StringUtil.isNotEmpty(userId)) {
                template.header(USER_ID, userId);
            }
        } catch (Exception e) {
            log.error("FeignRequestInterceptor apply error", e);
        }
    }
}