package com.ticketflow.trace;

import com.ticketflow.constant.Constant;
import com.ticketflow.threadlocal.BaseParameterHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 链路上下文工具测试：MDC 上下文透传与恢复、traceparent 提取/生成、旧格式消息兼容解包与魔法串不误拆。
 */
class TraceContextUtilTest {

    @BeforeEach
    @AfterEach
    void cleanContext() {
        MDC.clear();
        BaseParameterHolder.removeParameterMap();
    }

    @Test
    void testWrapAndUnwrapWithContext() {
        String testTraceId = "4bf92f3577b34da6a3ce929d0e0e4736";
        String testSpanId = "00f067aa0ba902b7";
        MDC.put(TraceContextUtil.TRACE_ID_KEY, testTraceId);
        MDC.put(TraceContextUtil.SPAN_ID_KEY, testSpanId);
        BaseParameterHolder.setParameter(Constant.USER_ID, "user-999");

        String originalPayload = "{\"orderNumber\":1001,\"programId\":2002}";
        String wrapped = TraceContextUtil.wrap(originalPayload);

        assertNotNull(wrapped);
        assertTrue(wrapped.contains(TraceMessageEnvelope.ENVELOPE_MAGIC));

        TraceContextUtil.UnwrapResult unwrapResult = TraceContextUtil.unwrap(wrapped);
        assertNotNull(unwrapResult);
        assertEquals(originalPayload, unwrapResult.getPayload());

        Map<String, String> headers = unwrapResult.getHeaders();
        assertNotNull(headers);
        assertEquals(testTraceId, headers.get(TraceContextUtil.TRACE_ID_KEY));
        assertEquals(testSpanId, headers.get(TraceContextUtil.SPAN_ID_KEY));
        assertEquals("user-999", headers.get(Constant.USER_ID));
        assertNotNull(headers.get(TraceContextUtil.TRACEPARENT));
        assertTrue(headers.get(TraceContextUtil.TRACEPARENT).contains(testTraceId));
    }

    @Test
    void testOpenScopeAndAutoClose() {
        String testTraceId = "12345678901234567890123456789012";
        String testSpanId = "1234567890123456";

        MDC.put(TraceContextUtil.TRACE_ID_KEY, "old-trace-id");

        Map<String, String> headers = Map.of(
                TraceContextUtil.TRACE_ID_KEY, testTraceId,
                TraceContextUtil.SPAN_ID_KEY, testSpanId,
                Constant.USER_ID, "new-user"
        );

        try (TraceContextHandle handle = TraceContextUtil.openScope(headers)) {
            assertNotNull(handle);
            assertEquals(testTraceId, MDC.get(TraceContextUtil.TRACE_ID_KEY));
            assertEquals(testSpanId, MDC.get(TraceContextUtil.SPAN_ID_KEY));
            assertEquals("new-user", BaseParameterHolder.getParameter(Constant.USER_ID));
        }

        // 验证退出 Scope 后恢复原有上下文
        assertEquals("old-trace-id", MDC.get(TraceContextUtil.TRACE_ID_KEY));
        assertNull(MDC.get(TraceContextUtil.SPAN_ID_KEY));
        assertNull(BaseParameterHolder.getParameter(Constant.USER_ID));
    }

    @Test
    void testUnwrapLegacyRawJsonMessage() {
        // 模拟未打包的旧格式订单取消 JSON 消息
        String legacyJson = "{\"messageTraceId\":12345,\"messageId\":67890,\"orderNumber\":999}";
        TraceContextUtil.UnwrapResult result = TraceContextUtil.unwrap(legacyJson);

        assertNotNull(result);
        assertEquals(legacyJson, result.getPayload());
        assertTrue(result.getHeaders().isEmpty());
    }

    @Test
    void testUnwrapLegacyRawStringMessage() {
        // 模拟未打包的旧格式 Redis Stream 节目 ID 纯字符串
        String legacyString = "1001";
        TraceContextUtil.UnwrapResult result = TraceContextUtil.unwrap(legacyString);

        assertNotNull(result);
        assertEquals("1001", result.getPayload());
        assertTrue(result.getHeaders().isEmpty());
    }

    @Test
    void testWrapAndUnwrapNullOrEmpty() {
        assertNull(TraceContextUtil.wrap(null));

        TraceContextUtil.UnwrapResult nullResult = TraceContextUtil.unwrap(null);
        assertNull(nullResult.getPayload());
        assertTrue(nullResult.getHeaders().isEmpty());

        TraceContextUtil.UnwrapResult emptyResult = TraceContextUtil.unwrap("");
        assertEquals("", emptyResult.getPayload());
        assertTrue(emptyResult.getHeaders().isEmpty());
    }

    @Test
    void testExtractTraceIdAndBuildTraceparent() {
        String customTraceId = "4bf92f3577b34da6a3ce929d0e0e4736";
        String traceparent = TraceContextUtil.buildTraceparent(customTraceId);

        assertNotNull(traceparent);
        assertTrue(traceparent.startsWith("00-" + customTraceId + "-"));
        assertEquals(customTraceId, TraceContextUtil.extractTraceId(traceparent));

        assertNull(TraceContextUtil.extractTraceId("invalid-header"));
        assertNull(TraceContextUtil.extractTraceId(null));
        assertNull(TraceContextUtil.extractTraceId("00-invalid-span-01"));
        assertNull(TraceContextUtil.extractTraceId("00-00000000000000000000000000000000-span-01"));

        String generated = TraceContextUtil.generateTraceId();
        assertNotNull(generated);
        assertEquals(32, generated.length());

        // 验证非法 traceId 传给 buildTraceparent 时会自动生成合法 TraceId
        String fallbackTraceparent = TraceContextUtil.buildTraceparent("invalid-trace-id");
        assertNotNull(fallbackTraceparent);
        String extracted = TraceContextUtil.extractTraceId(fallbackTraceparent);
        assertNotNull(extracted);
        assertTrue(TraceContextUtil.isValidTraceId(extracted));
    }

    @Test
    void testIsValidTraceId() {
        assertTrue(TraceContextUtil.isValidTraceId("4bf92f3577b34da6a3ce929d0e0e4736"));
        assertTrue(TraceContextUtil.isValidTraceId("0123456789abcdef0123456789ABCDEF"));

        assertFalse(TraceContextUtil.isValidTraceId(null));
        assertFalse(TraceContextUtil.isValidTraceId(""));
        assertFalse(TraceContextUtil.isValidTraceId("-"));
        assertFalse(TraceContextUtil.isValidTraceId("abc"));
        assertFalse(TraceContextUtil.isValidTraceId("00000000000000000000000000000000")); // 全 0 非法
        assertFalse(TraceContextUtil.isValidTraceId("4bf92f3577b34da6a3ce929d0e0e473g")); // 非 hex
        assertFalse(TraceContextUtil.isValidTraceId("4bf92f3577b34da6a3ce929d0e0e47361")); // 33位
    }

    @Test
    void testGetTraceIdFromMdcFallback() {
        assertNull(TraceContextUtil.getTraceId());
        MDC.put(TraceContextUtil.TRACE_ID_KEY, "test-trace-id-12345");
        assertEquals("test-trace-id-12345", TraceContextUtil.getTraceId());

        MDC.put(TraceContextUtil.TRACE_ID_KEY, "-");
        assertNull(TraceContextUtil.getTraceId());
    }

    /**
     * payload 里带信封标记字面量时不能被当成信封解析。
     * <p>
     * 必须匹配完整信封：业务消息正文里出现这段字面量（重放样本、日志引用、压测数据）
     * 不能被解析成信封，否则外层业务字段会被静默丢弃，而且连 warn 都没有。
     */
    @Test
    void businessPayloadContainingMagicIsNotUnwrapped() {
        String businessPayload = "{\"note\":\"x \\\"magic\\\":\\\""
                + TraceMessageEnvelope.ENVELOPE_MAGIC + "\\\" y\",\"orderNumber\":1001}";

        TraceContextUtil.UnwrapResult result = TraceContextUtil.unwrap(businessPayload);

        assertEquals(businessPayload, result.getPayload(), "业务 payload 必须原样返回，不能被当成信封");
        assertTrue(result.getHeaders().isEmpty());
    }

    @Test
    void nestedObjectContainingMagicFieldIsNotUnwrappedWhileRealWrapIsUnwrapped() {
        String nestedPayload = "{\"nested\":{\"magic\":\"" + TraceMessageEnvelope.ENVELOPE_MAGIC
                + "\"},\"orderNumber\":1001}";

        TraceContextUtil.UnwrapResult rawResult = TraceContextUtil.unwrap(nestedPayload);
        assertEquals(nestedPayload, rawResult.getPayload(),
                "嵌套字段含 magic 字面量的普通业务 JSON 不能被误解包为信封");
        assertTrue(rawResult.getHeaders().isEmpty());

        String wrapped = TraceContextUtil.wrap(nestedPayload);
        assertNotNull(wrapped);
        assertTrue(wrapped.startsWith("{\"magic\":\"" + TraceMessageEnvelope.ENVELOPE_MAGIC + "\""),
                "wrap() 序列化结果必须以 magic 字段开头: " + wrapped);

        TraceContextUtil.UnwrapResult unwrapped = TraceContextUtil.unwrap(wrapped);
        assertEquals(nestedPayload, unwrapped.getPayload());
    }

}