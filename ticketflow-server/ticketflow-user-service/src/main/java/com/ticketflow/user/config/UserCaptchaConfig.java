package com.ticketflow.user.config;

import lombok.Data;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 用户服务的验证码判定参数。
 *
 * 三个值都会被塞进 lua 脚本 checkNeedCaptcha.lua 的 ARGV，脚本里的判定阈值
 * 与这里的字段一一对应；改任一项都要同时看脚本。
 */
@Data
@Component
@ConfigurationProperties(prefix = "ticketflow.captcha")
public class UserCaptchaConfig {

    /** 单个 scope 在窗口期内触发验证码的次数阈值（脚本默认值 10） */
    @Value("${verify_captcha_threshold:10}")
    private int verifyCaptchaThreshold;

    /** 验证码 id 在 Redis 中的存活秒数（脚本默认值 60） */
    @Value("${verify_captcha_id_expire_time:60}")
    private int verifyCaptchaIdExpireTime;

    /**
     * 登录/注册是否强制走图形验证码。
     * <p>
     * 两个入口共用同一个判定（{@link com.ticketflow.user.service.CaptchaVerifier}）：
     * 1 = 永远要求（默认，生产口径）；0 = 由 RequestCounter 按 QPS 阈值决定。
     * 联调或压测时用环境变量 ALWAYS_VERIFY_CAPTCHA=0 临时放宽，不必改文件。
     * <p>
     * 生产环境请保持 1：登录是撞库的主要入口，仅靠"失败计数超阈值就拒"挡不住
     * 换手机号继续试——每个号都没超过阈值，全程不需要人机校验。
     */
    private int alwaysVerify = 1;
}
