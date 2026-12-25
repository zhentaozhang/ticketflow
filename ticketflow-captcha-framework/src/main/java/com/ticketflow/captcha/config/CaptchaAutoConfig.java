package com.ticketflow.captcha.config;

import com.ticketflow.captcha.service.CaptchaCacheService;
import com.ticketflow.captcha.util.ImageUtils;
import com.ticketflow.captcha.properties.AjCaptchaProperties;
import com.ticketflow.captcha.service.impl.BlockPuzzleCaptchaServiceImpl;
import com.ticketflow.captcha.service.impl.CaptchaCacheServiceRedisImpl;
import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;


/**
 * 验证码自动配置：固定 Redis 缓存 + 滑块验证码实现（实现类由 @Component 直接提供）。
 */
@Configuration
@Import(BlockPuzzleCaptchaServiceImpl.class)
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
        if (!ImageUtils.hasAnyImage()) {
            // 底图池为空时服务能启动、探活也通过，但每个用户的 get 都会返回
            // API_CAPTCHA_BASEMAP_NULL —— 表现为"验证码永远拿不到"，而监控上一切正常。
            // 直接把运行期故障提前成启动期失败。
            throw new IllegalStateException("验证码底图加载失败（original/slidingBlock 至少有一个为空），"
                    + "请检查 aj.captcha.jigsaw 配置与 classpath:defaultImages/jigsaw 资源");
        }
    }

    @Bean(name = "AjCaptchaCacheService")
    @Primary
    public CaptchaCacheService captchaCacheService(StringRedisTemplate redisTemplate) {
        return new CaptchaCacheServiceRedisImpl(redisTemplate);
    }
}