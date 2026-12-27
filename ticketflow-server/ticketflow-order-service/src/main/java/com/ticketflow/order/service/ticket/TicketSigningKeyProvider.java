package com.ticketflow.order.service.ticket;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 票面 HMAC 密钥提供者，支持按 keyId 轮换。
 * <p>
 * 票面二维码携带 keyId，验签时按 keyId 取对应密钥——<b>只取那一个</b>。
 * 轮换期间旧票仍然可核销，因为旧密钥还在 {@code signing-keys} 配置里，而不是靠"逐个试"。
 * 生产 profile 使用默认密钥或过短密钥会直接启动失败。
 */
@Slf4j
@Component
public class TicketSigningKeyProvider {

    public static final String DEFAULT_SECRET = "ticketflow-dev-secret-change-me";
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    /** 生产密钥最小长度：HMAC-SHA256 至少 256 位。 */
    private static final int MIN_PRODUCTION_SECRET_LENGTH = 32;

    private final String legacySecret;
    private final String signingKeysConfig;
    private final String configuredActiveKeyId;
    private final boolean allowDefaultSecret;
    private final String activeProfiles;

    private final Map<String, String> signingKeys = new LinkedHashMap<>();
    private String activeKeyId;

    @Autowired
    public TicketSigningKeyProvider(
            @Value("${ticketflow.ticket.hmac-secret:" + DEFAULT_SECRET + "}") String legacySecret,
            @Value("${ticketflow.ticket.signing-keys:}") String signingKeysConfig,
            @Value("${ticketflow.ticket.active-key-id:}") String configuredActiveKeyId,
            @Value("${ticketflow.ticket.allow-default-secret:false}") boolean allowDefaultSecret,
            Environment environment) {
        this(legacySecret, signingKeysConfig, configuredActiveKeyId, allowDefaultSecret,
                String.join(",", environment.getActiveProfiles()));
    }

    TicketSigningKeyProvider(String legacySecret, String signingKeysConfig,
                             String configuredActiveKeyId, boolean allowDefaultSecret,
                             String activeProfiles) {
        this.legacySecret = legacySecret;
        this.signingKeysConfig = signingKeysConfig;
        this.configuredActiveKeyId = configuredActiveKeyId;
        this.allowDefaultSecret = allowDefaultSecret;
        this.activeProfiles = activeProfiles;
    }

    @PostConstruct
    void initialize() {
        signingKeys.clear();
        if (signingKeysConfig != null && !signingKeysConfig.isBlank()) {
            for (String entry : signingKeysConfig.split(",")) {
                String[] parts = entry.trim().split(":", 2);
                if (parts.length != 2 || parts[0].isBlank() || parts[1].isBlank()) {
                    throw new IllegalStateException("ticketflow.ticket.signing-keys 格式必须为 keyId:secret");
                }
                signingKeys.put(parts[0].trim(), parts[1].trim());
            }
        }
        // 未配置 signing-keys 时回退到单密钥 v1，兼容既有票面二维码
        if (signingKeys.isEmpty()) {
            signingKeys.put("v1", legacySecret);
        }
        activeKeyId = configuredActiveKeyId == null || configuredActiveKeyId.isBlank()
                ? signingKeys.keySet().iterator().next()
                : configuredActiveKeyId.trim();
        if (!signingKeys.containsKey(activeKeyId)) {
            throw new IllegalStateException("active-key-id 未在 signing-keys 中定义: " + activeKeyId);
        }
        validateProductionSecret();
        log.info("票面签名密钥加载完成 activeKeyId={}, keys={}", activeKeyId, signingKeys.keySet());
    }

    /**
     * 当前签发使用的密钥标识（{@code active-key-id}，未配置时取 signing-keys 第一个）。
     */
    public String activeKeyId() {
        return activeKeyId;
    }

    /**
     * 用指定 keyId 对应的密钥对 {@code keyId|ticketNo|orderNumber} 做 HMAC-SHA256 签名。
     *
     * @param keyId       密钥标识
     * @param ticketNo    票号
     * @param orderNumber 订单号
     * @return 十六进制签名字符串
     * @throws IllegalStateException keyId 未配置
     */
    public String sign(String keyId, Long ticketNo, Long orderNumber) {
        String secret = signingKeys.get(keyId);
        if (secret == null) {
            throw new IllegalStateException("票面签名密钥不存在: " + keyId);
        }
        String payload = keyId + "|" + ticketNo + "|" + orderNumber;
        return hmac(secret, payload);
    }

    /**
     * 按票面携带的 keyId 只取对应密钥验签（常量时间比较）；keyId 未配置直接返回 false。
     *
     * @param keyId       票面携带的密钥标识
     * @param ticketNo    票号
     * @param orderNumber 订单号
     * @param signature   待校验签名
     * @return true 表示签名有效
     */
    public boolean verify(String keyId, Long ticketNo, Long orderNumber, String signature) {
        String secret = signingKeys.get(keyId);
        if (secret == null) {
            return false;
        }
        String expected = hmac(secret, keyId + "|" + ticketNo + "|" + orderNumber);
        return constantTimeEquals(expected, signature);
    }

    private void validateProductionSecret() {
        if (!isProductionProfile()) {
            return;
        }
        for (Map.Entry<String, String> entry : signingKeys.entrySet()) {
            String secret = entry.getValue();
            if (DEFAULT_SECRET.equals(secret) || secret.length() < MIN_PRODUCTION_SECRET_LENGTH) {
                if (allowDefaultSecret) {
                    log.warn("生产环境仍在使用默认或过短票面签名密钥 keyId={}，仅允许临时排障", entry.getKey());
                    continue;
                }
                throw new IllegalStateException(
                        "生产环境必须配置至少 " + MIN_PRODUCTION_SECRET_LENGTH
                                + " 位的票面签名密钥，禁止使用默认值; keyId=" + entry.getKey());
            }
        }
    }

    private boolean isProductionProfile() {
        if (activeProfiles == null || activeProfiles.isBlank()) {
            return false;
        }
        for (String profile : activeProfiles.split(",")) {
            String normalized = profile.trim().toLowerCase();
            if ("pro".equals(normalized) || "prod".equals(normalized)
                    || "production".equals(normalized)) {
                return true;
            }
        }
        return false;
    }

    private String hmac(String secret, String payload) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
            byte[] digest = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte value : digest) {
                hex.append(String.format("%02x", value));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("票面签名失败", e);
        }
    }

    private boolean constantTimeEquals(String expected, String actual) {
        if (actual == null) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }
}
