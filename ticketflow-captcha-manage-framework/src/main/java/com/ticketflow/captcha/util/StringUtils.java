package com.ticketflow.captcha.util;

/**
 * 验证码模块的最小字符串工具（aj-captcha 语义）。
 *
 * <p>{@link #isBlank} 对字符串 {@code "null"} 也判定为空（与 aj-captcha 上游实现一致），
 * 不能直接替换成 Spring 的 {@code hasText}，否则 base64 字段为字面量 "null" 时行为会变。</p>
 */
public final class StringUtils {

    private StringUtils() {
    }

    public static boolean isEmpty(String str) {
        return str == null || str.isEmpty();
    }

    public static boolean isBlank(String str) {
        if (str == null || str.isEmpty()) {
            return true;
        }
        if ("null".equalsIgnoreCase(str.trim())) {
            return true;
        }
        for (int i = 0; i < str.length(); i++) {
            if (!Character.isWhitespace(str.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    public static boolean equals(String str1, String str2) {
        return str1 == null ? str2 == null : str1.equals(str2);
    }
}