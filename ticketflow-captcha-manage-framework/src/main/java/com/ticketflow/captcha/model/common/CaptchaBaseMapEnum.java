package com.ticketflow.captcha.model.common;

/**
 * 滑块验证码底图类型——只保留滑块拼图需要的两张底图。
 */
public enum CaptchaBaseMapEnum {

    ORIGINAL("ORIGINAL"),
    SLIDING_BLOCK("SLIDING_BLOCK");

    private final String codeValue;

    CaptchaBaseMapEnum(String codeValue) {
        this.codeValue = codeValue;
    }

    public String getCodeValue() {
        return this.codeValue;
    }
}