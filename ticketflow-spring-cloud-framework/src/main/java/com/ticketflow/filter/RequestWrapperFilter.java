package com.ticketflow.filter;

import com.ticketflow.request.CustomizeRequestWrapper;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;

/**
 * Request 包装过滤器：将原始 request 包装为 CustomizeRequestWrapper，
 * 使得 request body 可重复读取（ServletInputStream 默认只能读一次）。
 *
 * 支付宝回调需要原始 body 做 RSA2 验签，且后续还要从 body 解析参数；
 * 只在该路径包装，避免所有请求都为可重复读 body 付出一次完整拷贝。
 */
public class RequestWrapperFilter extends OncePerRequestFilter {
    
    @Override
    protected void doFilterInternal(final HttpServletRequest request, final HttpServletResponse response, 
                                    final FilterChain filterChain) throws ServletException, IOException {
        // 只有渠道回调需要读取原始 body 做验签，其余请求不缓存 body，避免每个请求都多一次内存拷贝。
        //
        // 判定必须覆盖所有渠道回调：以前只认 /alipay/notify，路径一漂（网关加前缀、nginx 重写、
        // controller 改映射）body 就不再被包装，回调路径上 params 会是空 Map 后直接返回 FAILURE，
        // 而唯一日志是"收到回调通知 params : {}"（空对象）—— 完全看不出根因。
        if (request.getRequestURI().endsWith("/notify")) {
            filterChain.doFilter(new CustomizeRequestWrapper(request), response);
            return;
        }
        filterChain.doFilter(request, response);
    }
}