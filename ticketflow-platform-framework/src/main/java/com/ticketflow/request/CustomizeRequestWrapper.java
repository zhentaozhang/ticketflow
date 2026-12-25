package com.ticketflow.request;

import com.ticketflow.util.StringUtil;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * 可重复读取的 Request 包装器。
 * 缓存请求体到内存中，配合 RequestWrapperFilter 使用，
 * 支持多次读取（如支付宝回调验签 + 业务参数解析）。
 */
public final class CustomizeRequestWrapper extends HttpServletRequestWrapper {

    private final String requestBody;

    public CustomizeRequestWrapper(HttpServletRequest request) throws IOException {
        super(request);
        String body = StringUtil.inputStreamConvertString(request.getInputStream());
        this.requestBody = body != null ? body : "";
    }

    /**
     * 每次调用都返回一个指向同一份缓存内容的新流，因此下游可以重复读取请求体。
     * <p>
     * 不支持异步读取：容器以同步方式消费 body，{@code setReadListener} 直接抛异常，
     * 避免静默忽略异步回调导致请求看起来"没读完"。
     */
    @Override
    public ServletInputStream getInputStream() {
        final ByteArrayInputStream byteArrayInputStream =
                new ByteArrayInputStream(requestBody.getBytes(StandardCharsets.UTF_8));
        return new ServletInputStream() {
            @Override
            public int read() {
                return byteArrayInputStream.read();
            }

            @Override
            public boolean isFinished() {
                return byteArrayInputStream.available() == 0;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener listener) {
                throw new UnsupportedOperationException("Async ReadListener is not supported");
            }
        };
    }

    @Override
    public BufferedReader getReader() {
        return new BufferedReader(new InputStreamReader(this.getInputStream(), StandardCharsets.UTF_8));
    }

    public String getRequestBody() {
        return this.requestBody;
    }
}
