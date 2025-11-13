package com.ticketflow.captcha.config;

import com.ticketflow.captcha.service.CaptchaCacheService;
import com.ticketflow.captcha.util.ImageUtils;
import com.ticketflow.captcha.properties.AjCaptchaProperties;
import com.ticketflow.captcha.service.impl.CaptchaCacheServiceRedisImpl;
import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;


/**
 * 验证码自动配置：固定 Redis 缓存 + 滑块验证码实现（实现类由 @Component 直接提供）。
 */
@Configuration
@EnableConfigurationProperties(AjCaptchaProperties.class)
public class CaptchaAutoConfig {

    /**
     * 滑块底图路径。只留这一个值，不留整个 @ConfigurationProperties 对象：
     * 配置对象在运行期仍可能被 Spring 的绑定流程改写，本类只在启动时用一次。
     */
    private final String jigsawPath;

    public CaptchaAutoConfig(AjCaptchaProperties config) {
        this.jigsawPath = config.getJigsaw();
    }

    @PostConstruct
    public void init() {
        ImageUtils.cacheImage(jigsawPath);
    }

    @Bean(name = "AjCaptchaCacheService")
    @Primary
    public CaptchaCacheService captchaCacheService(StringRedisTemplate redisTemplate) {
        return new CaptchaCacheServiceRedisImpl(redisTemplate);
    }
}