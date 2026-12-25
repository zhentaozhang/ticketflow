package com.ticketflow.redis.config;

import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisCacheClient;
import com.ticketflow.redis.session.UserSessionStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.Locale;
import java.util.Set;

/**
 * Redis 缓存自动配置。将 RedisCacheClient 注册为 Spring Bean，提供统一缓存操作入口。
 */
@Slf4j
public class RedisCacheAutoConfig {

    /**
     * 本地/默认签名密钥。生产环境必须通过 SESSION_SIGN_SECRET 覆盖，
     * 否则会话签名可被已知密钥伪造。
     */
    private static final String DEV_DEFAULT_SESSION_SECRET = "ticketflow-dev-session-secret";

    /**
     * 部署模板里的占位符（k8s/base/secret.yaml 的 REPLACE_ME 等）。
     * 用占位符做 HMAC 密钥等于公开密钥，任何人都能伪造登录态，因此发现即启动失败。
     */
    private static final Set<String> PLACEHOLDER_SECRETS = Set.of("REPLACE_ME", "CHANGE_ME", "TODO", "PLACEHOLDER");

    @Bean
    public RedisCacheClient redisCache(@Qualifier("redisToolStringRedisTemplate") StringRedisTemplate stringRedisTemplate){
        return new RedisCacheClient(stringRedisTemplate);
    }

    /**
     * 登录会话读写器：写入时对会话负载签名，读取时验签，避免「Redis key 存在」被当作合法登录态。
     */
    @Bean
    public UserSessionStore userSessionStore(RedisCache redisCache,
                                             @Value("${ticketflow.session.sign-secret:" + DEV_DEFAULT_SESSION_SECRET + "}") String signSecret) {
        if (signSecret == null || signSecret.trim().isEmpty()) {
            throw new IllegalStateException("ticketflow.session.sign-secret 不能为空：会话签名密钥缺失会导致登录态无法校验");
        }
        if (PLACEHOLDER_SECRETS.contains(signSecret.trim().toUpperCase(Locale.ROOT))) {
            throw new IllegalStateException("ticketflow.session.sign-secret 仍是占位值 [" + signSecret
                    + "]，请通过环境变量 SESSION_SIGN_SECRET 注入强随机密钥后再启动；否则登录态签名可被伪造");
        }
        if (DEV_DEFAULT_SESSION_SECRET.equals(signSecret)) {
            log.warn("会话签名使用内置默认密钥（仅限本地开发）：请用 SESSION_SIGN_SECRET 覆盖后再部署");
        }
        return new UserSessionStore(redisCache, signSecret);
    }
}
