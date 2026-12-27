package com.ticketflow.jwt;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import lombok.extern.slf4j.Slf4j;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * JWT Token 编解码工具（基于 JDK 原生 HmacSHA256，零第三方/JAXB 依赖）。
 * <p>
 * createToken(id, info, ttlMillis, tokenSecret) → 签发标准 HS256 JWT
 * parseToken(token, secret) → 校验签名与过期时间（定长时间签名比对），失败统一抛 TicketFlowFrameException(TOKEN_EXPIRE)
 */
@Slf4j
public final class TokenUtil {

    private static final String HMAC_SHA256 = "HmacSHA256";
    private static final String HEADER_JSON = "{\"alg\":\"HS256\",\"typ\":\"JWT\"}";
    private static final String ENCODED_HEADER = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(HEADER_JSON.getBytes(StandardCharsets.UTF_8));

    private TokenUtil() {
    }

    /**
     * 签发 HS256 JWT。
     * <p>
     * {@code ttlMillis < 0} 时不写 {@code exp}（永不过期），否则按秒写入过期时间。
     *
     * @return 三段式 token（header.payload.signature）
     * @throws IllegalArgumentException {@code tokenSecret} 为空
     */
    public static String createToken(String id, String info, long ttlMillis, String tokenSecret) {
        if (tokenSecret == null || tokenSecret.isEmpty()) {
            throw new IllegalArgumentException("tokenSecret must not be empty");
        }
        long nowSeconds = System.currentTimeMillis() / 1000L;
        Map<String, Object> claims = new LinkedHashMap<>(4);
        claims.put("jti", id);
        claims.put("iat", nowSeconds);
        claims.put("sub", info);
        if (ttlMillis >= 0) {
            long expSeconds = (System.currentTimeMillis() + ttlMillis) / 1000L;
            claims.put("exp", expSeconds);
        }
        String payloadJson = JSON.toJSONString(claims);
        String encodedPayload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));
        String signingInput = ENCODED_HEADER + "." + encodedPayload;
        String signature = signHmacSha256(signingInput, tokenSecret);
        return signingInput + "." + signature;
    }

    /**
     * 校验签名与过期时间后返回 {@code sub}（签发时写入的 info）。
     * <p>
     * 格式错误、签名不匹配、已过期都统一抛 {@code TOKEN_EXPIRE}，调用方只需处理一种失败。
     *
     * @return 签发时写入的 sub
     * @throws TicketFlowFrameException 任何校验失败
     */
    public static String parseToken(String token, String tokenSecret) {
        if (token == null || token.isEmpty() || tokenSecret == null || tokenSecret.isEmpty()) {
            log.error("parseToken error: token or secret is empty");
            throw new TicketFlowFrameException(BaseCode.TOKEN_EXPIRE);
        }
        try {
            String[] parts = token.split("\\.");
            if (parts.length != 3) {
                throw new IllegalArgumentException("Invalid JWT format");
            }
            String signingInput = parts[0] + "." + parts[1];
            String expectedSig = signHmacSha256(signingInput, tokenSecret);
            // 常量时间比较，避免按字节提前返回泄露签名
            if (!MessageDigest.isEqual(
                    expectedSig.getBytes(StandardCharsets.UTF_8),
                    parts[2].getBytes(StandardCharsets.UTF_8))) {
                throw new IllegalArgumentException("Invalid JWT signature");
            }
            byte[] payloadBytes = Base64.getUrlDecoder().decode(parts[1]);
            JSONObject claims = JSON.parseObject(new String(payloadBytes, StandardCharsets.UTF_8));
            if (claims == null) {
                throw new IllegalArgumentException("Empty JWT claims");
            }
            Long exp = claims.getLong("exp");
            long nowSeconds = System.currentTimeMillis() / 1000L;
            if (exp != null && nowSeconds >= exp) {
                throw new IllegalArgumentException("JWT expired");
            }
            return claims.getString("sub");
        } catch (TicketFlowFrameException e) {
            throw e;
        } catch (Exception e) {
            log.error("parseToken error", e);
            throw new TicketFlowFrameException(BaseCode.TOKEN_EXPIRE);
        }
    }

    private static String signHmacSha256(String signingInput, String secret) {
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256);
            byte[] keyBytes = decodeSecretBytes(secret);
            mac.init(new SecretKeySpec(keyBytes, HMAC_SHA256));
            byte[] rawHmac = mac.doFinal(signingInput.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(rawHmac);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to sign JWT with HmacSHA256", e);
        }
    }

    private static byte[] decodeSecretBytes(String secret) {
        return secret.getBytes(StandardCharsets.UTF_8);
    }
}
