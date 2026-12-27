package com.ticketflow.order.service.ticket;


import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 票面签名密钥测试：按 keyId 单密钥验签、生产环境拒绝默认/短密钥、activeKeyId 必须存在。
 */
class TicketSigningKeyProviderTest {

    private static final String LONG_SECRET = "0123456789abcdef0123456789abcdef";
    private static final String SECOND_SECRET = "fedcba9876543210fedcba9876543210";

    @Test
    void activeKeySignsAndVerifiesNewQrPayload() {
        TicketSigningKeyProvider provider = new TicketSigningKeyProvider(
                LONG_SECRET, "v2:" + SECOND_SECRET + ",v1:" + LONG_SECRET, "v2", false, "it");
        provider.initialize();

        String signature = provider.sign("v2", 11L, 22L);

        assertTrue(provider.verify("v2", 11L, 22L, signature));
        assertFalse(provider.verify("v1", 11L, 22L, signature));
        assertFalse(provider.verify("missing", 11L, 22L, signature));
    }

    @Test
    void verifyUsesOnlyTheKeyIndicatedByKeyId() throws Exception {
        // 轮换期：两个密钥都在配置里，但验签只认二维码自己带的那个 keyId。
        // 没有 3 段历史票面，逐个试密钥只会放大一次验签可试的密钥数量。
        TicketSigningKeyProvider provider = new TicketSigningKeyProvider(
                LONG_SECRET, "v2:" + SECOND_SECRET + ",v1:" + LONG_SECRET, "v2", false, "it");
        provider.initialize();

        String v1Signature = hmac(LONG_SECRET, "v1|11|22");
        String v2Signature = hmac(SECOND_SECRET, "v2|11|22");
        assertTrue(provider.verify("v1", 11L, 22L, v1Signature), "旧 keyId 的票仍可核销");
        assertTrue(provider.verify("v2", 11L, 22L, v2Signature));
        // 拿 v1 的签名去冒充 v2 必须失败：不做交叉尝试
        assertFalse(provider.verify("v2", 11L, 22L, v1Signature));
        assertFalse(provider.verify("v1", 11L, 22L, v2Signature));
    }

    @Test
    void productionRejectsDefaultOrShortSecret() {
        TicketSigningKeyProvider defaultProvider = new TicketSigningKeyProvider(
                TicketSigningKeyProvider.DEFAULT_SECRET, "", "", false, "pro");
        assertThrows(IllegalStateException.class, defaultProvider::initialize);

        TicketSigningKeyProvider shortProvider = new TicketSigningKeyProvider(
                "short", "", "", false, "prod");
        assertThrows(IllegalStateException.class, shortProvider::initialize);
    }

    @Test
    void productionAcceptsLongConfiguredKeys() throws Exception {
        TicketSigningKeyProvider provider = new TicketSigningKeyProvider(
                TicketSigningKeyProvider.DEFAULT_SECRET,
                "v2:" + SECOND_SECRET + ",v1:" + LONG_SECRET, "v2", false, "production");

        provider.initialize();

        assertTrue(provider.verify("v2", 11L, 22L, provider.sign("v2", 11L, 22L)));
        // 未在 signing-keys 里声明的密钥不参与验签，不会回退到默认密钥重试
        assertFalse(provider.verify("v2", 11L, 22L,
                hmac(TicketSigningKeyProvider.DEFAULT_SECRET, "v2|11|22")));
    }

    @Test
    void activeKeyMustExist() {
        TicketSigningKeyProvider provider = new TicketSigningKeyProvider(
                LONG_SECRET, "v1:" + LONG_SECRET, "v2", false, "it");

        assertThrows(IllegalStateException.class, provider::initialize);
    }

    private String hmac(String secret, String payload) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] digest = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder(digest.length * 2);
        for (byte value : digest) {
            hex.append(String.format("%02x", value));
        }
        return hex.toString();
    }
}
