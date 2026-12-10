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
