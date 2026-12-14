package com.ticketflow.util;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * 安全路径归一化工具。
 * <p>
 * 网关封禁内部路径、下游内部令牌过滤都必须基于同一套归一化结果，
 * 否则两套实现一旦漂移，就会出现“网关放行、下游命中内部接口”的绕过窗口。
 */
public final class PathCanonicalizer {

    private PathCanonicalizer() {
    }

    /**
     * 把请求路径归一化成可用于安全匹配的规范形式。
     * <p>
     * 最多解码两次：只解一次无法还原 {@code %252e%252e} 这类双重编码，攻击者可以借此让
     * 封禁规则与实际路由看到不同的路径。非法百分号编码时保留原串继续处理，不在这里抛错，
     * 是否放行由调用方的路径匹配规则决定——但不能静默当成安全路径。
     * <p>
     * 之后统一分隔符、去掉 {@code ;jsessionid=...} 形式的路径参数、消解 {@code .} 与 {@code ..}，
     * 把路径收敛成与下游框架实际路由最接近的形式。
     *
     * @param path 原始请求路径
     * @return 以 {@code /} 开头的规范路径；入参为 null 或空串时原样返回
     */
    public static String canonicalize(String path) {
        if (path == null || path.isEmpty()) {
            return path;
        }
        String result = path;
        for (int i = 0; i < 2; i++) {
            String decoded = decodeOnce(result);
            if (decoded == null || decoded.equals(result)) {
                break;
            }
            result = decoded;
        }
        result = result.replace('\\', '/');
        Deque<String> segments = new ArrayDeque<>();
        for (String segment : result.split("/", -1)) {
            int pathParamIndex = segment.indexOf(';');
            if (pathParamIndex >= 0) {
                segment = segment.substring(0, pathParamIndex);
            }
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if ("..".equals(segment)) {
                segments.pollLast();
                continue;
            }
            segments.addLast(segment);
        }
        StringBuilder builder = new StringBuilder("/");
        boolean first = true;
        for (String segment : segments) {
            if (!first) {
                builder.append('/');
            }
            builder.append(segment);
            first = false;
        }
        return builder.toString();
    }

    private static String decodeOnce(String value) {
        try {
            // 路径中的 '+' 不是空格，先编码再交给 URLDecoder。
            return URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            // 非法百分号编码保留原串继续处理，不能静默放行。
            return null;
        }
    }
}
