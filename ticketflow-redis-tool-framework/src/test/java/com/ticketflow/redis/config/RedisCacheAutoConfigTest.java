package com.ticketflow.redis.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 会话签名密钥配置守卫用例。
 * <p>
 * 背景：k8s/base/secret.yaml 的 SESSION_SIGN_SECRET 是 REPLACE_ME 占位符。HMAC 密钥一旦是公开常量，
 * 攻击者可以自己签一份 user_login_{code}_{userId} 写进 Redis（或直接伪造外层签名），从而绕过登录校验。
 * 所以占位符必须在启动阶段被拒绝；docker-compose 的开发态默认值只告警不阻断。
 */
class RedisCacheAutoConfigTest {

    private final RedisCacheAutoConfig config = new RedisCacheAutoConfig();

    @Test
    @DisplayName("REPLACE_ME 占位密钥必须让启动失败")
    void placeholderSecretShouldFailFast() {
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> config.userSessionStore(null, "REPLACE_ME"));
        assertTrue(ex.getMessage().contains("SESSION_SIGN_SECRET"));
    }

    @Test
    @DisplayName("空密钥仍然启动失败，保持原有行为")
    void blankSecretShouldFailFast() {
        assertThrows(IllegalStateException.class, () -> config.userSessionStore(null, "   "));
    }

    @Test
    @DisplayName("开发态默认密钥允许启动（仅告警）")
    void devDefaultSecretShouldStart() {
        assertDoesNotThrow(() -> config.userSessionStore(null, "ticketflow-dev-session-secret"));
    }

    @Test
    @DisplayName("真实强随机密钥正常构建会话读写器")
    void strongSecretShouldBuildStore() {
        assertDoesNotThrow(() -> config.userSessionStore(null, "s3cr3t-9f2c41d0b7e84a1c"));
    }
}
