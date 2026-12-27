package com.ticketflow.filter;

import com.ticketflow.threadlocal.BaseParameterHolder;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;

import static com.ticketflow.constant.Constant.CODE;
import static com.ticketflow.constant.Constant.USER_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 基础参数过滤器测试：请求头写入线程上下文并在链路结束后清理，空请求头场景同样清理。
 */
class BaseParameterFilterTest {

    @Test
    void shouldCaptureAndCleanContextAroundChain() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getHeader(USER_ID)).thenReturn("user-1");
        when(request.getHeader(CODE)).thenReturn("2");
        HttpServletResponse response = mock(HttpServletResponse.class);
        FilterChain chain = mock(FilterChain.class);
        doAnswer(invocation -> {
            assertEquals("user-1", BaseParameterHolder.getParameter(USER_ID));
            assertEquals("2", BaseParameterHolder.getParameter(CODE));
            return null;
        }).when(chain).doFilter(request, response);

        new BaseParameterFilter().doFilter(request, response, chain);

        assertNull(BaseParameterHolder.getParameter(USER_ID));
        assertNull(BaseParameterHolder.getParameter(CODE));
    }

    @Test
    void shouldSkipEmptyHeadersAndStillClean() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        FilterChain chain = mock(FilterChain.class);
        doAnswer(invocation -> {
            assertNull(BaseParameterHolder.getParameter(USER_ID));
            return null;
        }).when(chain).doFilter(request, response);

        new BaseParameterFilter().doFilter(request, response, chain);

        assertNull(BaseParameterHolder.getParameter(USER_ID));
    }

}
