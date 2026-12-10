package com.ticketflow.service;

import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
    void legacyQrCanStillVerifyWithAnyRotatedKey() throws Exception {
        TicketSigningKeyProvider provider = new TicketSigningKeyProvider(
                LONG_SECRET, "v2:" + SECOND_SECRET + ",v1:" + LONG_SECRET, "v2", false, "it");
        provider.initialize();

        assertTrue(provider.verifyLegacy(11L, 22L, hmac(LONG_SECRET, "11|22")));
        assertTrue(provider.verifyLegacy(11L, 22L, hmac(SECOND_SECRET, "11|22")));
        assertFalse(provider.verifyLegacy(11L, 22L, "tampered"));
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
        assertFalse(provider.verifyLegacy(11L, 22L,
                hmac(TicketSigningKeyProvider.DEFAULT_SECRET, "11|22")));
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
