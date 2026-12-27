package com.ticketflow.user.enums;

/**
 * 验证码校验标识枚举。控制接口是否需要经过验证码校验。
 * 取值: NO(不需要), YES(需要)
 * <p>
 * 仅 user-service 的注册组合链读取；值以字符串形式存进 Redis 注册上下文。
 */
public enum VerifyCaptcha {

    /** 不需要验证码校验。 */
    NO("no"),

    /** 需要验证码校验。 */
    YES("yes");

    private final String value;

    VerifyCaptcha(String value) {
        this.value = value;
    }

    public String getValue() {
        return value;
    }
}
