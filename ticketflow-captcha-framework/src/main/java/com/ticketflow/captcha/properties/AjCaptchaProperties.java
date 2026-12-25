package com.ticketflow.captcha.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 滑块验证码配置：只保留底图路径。
 */
@Data
@ConfigurationProperties(AjCaptchaProperties.PREFIX)
public class AjCaptchaProperties {

    public static final String PREFIX = "aj.captcha";

    /** 自定义滑块底图路径；为空时使用 classpath 下的 defaultImages。 */
    private String jigsaw = "";
}