package com.ticketflow.program.waitingroom;

import com.ticketflow.security.AdmissionPassSigner;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

import java.util.Locale;
import java.util.Set;

/**
 * 虚拟排队室通行证签发器配置。
 */
@Slf4j
@Configuration
public class WaitingRoomConfig {

    /** 本地开发默认密钥：生产环境禁止使用，否则可伪造通行证绕过排队室 */
    static final String DEFAULT_SECRET = "ticketflow-dev-waiting-room-secret";
    private static final int MIN_PRODUCTION_SECRET_LENGTH = 32;
    private static final Set<String> PLACEHOLDER_SECRETS = Set.of("REPLACE_ME", "CHANGE_ME", "TODO", "PLACEHOLDER");

    @Bean
    public AdmissionPassSigner admissionPassSigner(
            @Value("${ticketflow.waiting-room.key-id:v1}") String keyId,
            @Value("${ticketflow.waiting-room.secret:${WAITING_ROOM_PASS_SECRET:" + DEFAULT_SECRET + "}}")
            String secret,
            Environment environment) {
        validateProductionSecret(secret, environment);
        return new AdmissionPassSigner(keyId, secret);
    }

    private void validateProductionSecret(String secret, Environment environment) {
        if (!isProductionProfile(environment)) {
            return;
        }
        String normalized = secret == null ? "" : secret.trim();
        if (DEFAULT_SECRET.equals(normalized) || normalized.length() < MIN_PRODUCTION_SECRET_LENGTH
                || PLACEHOLDER_SECRETS.contains(normalized.toUpperCase(Locale.ROOT))) {
            throw new IllegalStateException("生产环境必须配置至少 " + MIN_PRODUCTION_SECRET_LENGTH
                    + " 位的排队室通行证密钥（ticketflow.waiting-room.secret / WAITING_ROOM_PASS_SECRET），禁止使用默认值");
        }
    }

    private boolean isProductionProfile(Environment environment) {
        return environment.acceptsProfiles(Profiles.of("pro", "prod", "production"));
    }
}
