package com.ticketflow.filter;

import com.ticketflow.threadlocal.BaseParameterHolder;
import com.ticketflow.util.StringUtil;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;

import static com.ticketflow.constant.Constant.CODE;
import static com.ticketflow.constant.Constant.USER_ID;

/**
 * 下游微服务接收端过滤器：把 Gateway/Feign 传下来的 userId、code 写进 ThreadLocal 与 MDC，请求结束清理。
 * <p>
 * 只读 Header 不读 body（body 只在支付宝回调等需要验签的入口按需缓存）。
 * 必须清理是因为 Tomcat 线程复用，残留的 ThreadLocal 会被下一个请求读到。
 * trace_id/span_id 由 OpenTelemetry Agent 注入 MDC，不在这里处理。
 */
@Slf4j
public class BaseParameterFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(final HttpServletRequest request, final HttpServletResponse response, final FilterChain filterChain) throws ServletException, IOException {
        String userId = request.getHeader(USER_ID);
        String code = request.getHeader(CODE);

        try {
            if (StringUtil.isNotEmpty(userId)) {
                BaseParameterHolder.setParameter(USER_ID, userId);
                MDC.put(USER_ID, userId);
            }
            if (StringUtil.isNotEmpty(code)) {
                BaseParameterHolder.setParameter(CODE, code);
                MDC.put(CODE, code);
            }
            filterChain.doFilter(request, response);
        } finally {
            BaseParameterHolder.removeParameter(USER_ID);
            MDC.remove(USER_ID);
            BaseParameterHolder.removeParameter(CODE);
            MDC.remove(CODE);
        }
    }
}
