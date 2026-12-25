package com.ticketflow.security;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 虚拟排队室无状态准入通行证签发/验签器（HMAC-SHA256）。
 * <p>
 * 格式：Base64Url(v1|keyId|userId|programId|seqNo|expireEpochMs|sig)，
 * sig = Base64Url(HMAC_SHA256(secret, payload))；网关纯内存验签，零 Redis 访问。
 */
public final class AdmissionPassSigner {

    public static final String HEADER = "X-Admission-Pass";
    public static final String VERSION = "v1";
    /** 默认通行证有效期：60 秒，过期需重新取号，避免长期绕过排队。 */
    public static final long DEFAULT_TTL_MILLIS = 60_000L;

    private static final String HMAC_ALGORITHM = "HmacSHA256";

    /** 按 keyId 保存多把密钥：轮换期间旧通行证仍可用旧 keyId 验签，新签发只用 activeKeyId。 */
    private final Map<String, String> secretsByKeyId;
    private final String activeKeyId;

    public AdmissionPassSigner(String keyId, String secret) {
        this(Map.of(keyId, secret), keyId);
    }

    public AdmissionPassSigner(Map<String, String> secretsByKeyId, String activeKeyId) {
        if (secretsByKeyId == null || secretsByKeyId.isEmpty()
                || activeKeyId == null || !secretsByKeyId.containsKey(activeKeyId)) {
            throw new IllegalArgumentException("准入通行证密钥配置不能为空");
        }
        this.secretsByKeyId = new LinkedHashMap<>(secretsByKeyId);
        this.activeKeyId = activeKeyId;
    }

    public String issue(String userId, Long programId, Long seqNo) {
        return issue(userId, programId, seqNo, System.currentTimeMillis(), DEFAULT_TTL_MILLIS);
    }

    public String issue(String userId, Long programId, Long seqNo, long nowEpochMs, long ttlMillis) {
        if (userId == null || programId == null || seqNo == null || ttlMillis <= 0) {
            throw new IllegalArgumentException("通行证参数非法");
        }
        long expireEpochMs = nowEpochMs + ttlMillis;
        String payload = String.join("|", VERSION, activeKeyId, userId,
                String.valueOf(programId), String.valueOf(seqNo), String.valueOf(expireEpochMs));
        String signature = sign(payload, secretsByKeyId.get(activeKeyId));
        return encode(payload + "|" + signature);
    }

    public Optional<AdmissionPassClaims> verify(String token, String expectedUserId, Long expectedProgramId) {
        return verify(token, expectedUserId, expectedProgramId, System.currentTimeMillis());
    }

    public Optional<AdmissionPassClaims> verify(String token, String expectedUserId,
                                                Long expectedProgramId, long nowEpochMs) {
        if (token == null || token.isEmpty() || expectedUserId == null) {
            return Optional.empty();
        }
        String decoded;
        try {
            decoded = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        String[] parts = decoded.split("\\|", -1);
        if (parts.length != 7 || !VERSION.equals(parts[0])) {
            return Optional.empty();
        }
        String keyId = parts[1];
        String secret = secretsByKeyId.get(keyId);
        if (secret == null) {
            return Optional.empty();
        }
        String payload = String.join("|", parts[0], parts[1], parts[2], parts[3], parts[4], parts[5]);
        String expectedSignature = sign(payload, secret);
        // 常量时间比较，避免按字节提前返回泄露签名
        if (!MessageDigest.isEqual(expectedSignature.getBytes(StandardCharsets.UTF_8),
                parts[6].getBytes(StandardCharsets.UTF_8))) {
            return Optional.empty();
        }
        if (!Objects.equals(expectedUserId, parts[2])) {
            return Optional.empty();
        }
        long programId;
        long seqNo;
        long expireEpochMs;
        try {
            programId = Long.parseLong(parts[3]);
            seqNo = Long.parseLong(parts[4]);
            expireEpochMs = Long.parseLong(parts[5]);
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
        if ((expectedProgramId != null && programId != expectedProgramId) || expireEpochMs <= nowEpochMs) {
            return Optional.empty();
        }
        return Optional.of(new AdmissionPassClaims(keyId, parts[2], programId, seqNo, expireEpochMs));
    }

    public String activeKeyId() {
        return activeKeyId;
    }

    private String sign(String payload, String secret) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
            return encodeBytes(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("准入通行证签名失败", e);
        }
    }

    private String encode(String text) {
        return encodeBytes(text.getBytes(StandardCharsets.UTF_8));
    }

    private String encodeBytes(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public record AdmissionPassClaims(String keyId, String userId, Long programId,
                                      Long seqNo, long expireEpochMs) {
    }
}
