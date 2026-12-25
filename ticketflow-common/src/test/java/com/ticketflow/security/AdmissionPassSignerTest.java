package com.ticketflow.security;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 无状态准入通行证签发/验签测试。
 */
class AdmissionPassSignerTest {

    private final AdmissionPassSigner signer =
            new AdmissionPassSigner(Map.of("k1", "secret-1", "k2", "secret-2"), "k1");

    @Test
    void issueAndVerifySuccess() {
        String token = signer.issue("100", 200L, 1L, 1000L, 60_000L);

        Optional<AdmissionPassSigner.AdmissionPassClaims> claims =
                signer.verify(token, "100", 200L, 2000L);

        assertTrue(claims.isPresent());
        assertEquals("k1", claims.get().keyId());
        assertEquals("100", claims.get().userId());
        assertEquals(200L, claims.get().programId());
        assertEquals(1L, claims.get().seqNo());
        assertEquals(61_000L, claims.get().expireEpochMs());
    }

    @Test
    void tamperedTokenShouldBeRejected() {
        String token = signer.issue("100", 200L, 1L, 1000L, 60_000L);
        String tampered = token.substring(0, token.length() - 1)
                + (token.endsWith("A") ? "B" : "A");

        assertTrue(signer.verify(tampered, "100", 200L, 2000L).isEmpty());
    }

    @Test
    void expiredTokenShouldBeRejected() {
        String token = signer.issue("100", 200L, 1L, 1000L, 60_000L);

        assertTrue(signer.verify(token, "100", 200L, 61_000L).isEmpty());
    }

    @Test
    void wrongUserOrProgramShouldBeRejected() {
        String token = signer.issue("100", 200L, 1L, 1000L, 60_000L);

        assertTrue(signer.verify(token, "999", 200L, 2000L).isEmpty());
        assertTrue(signer.verify(token, "100", 201L, 2000L).isEmpty());
    }

    @Test
    void unknownKeyIdShouldBeRejected() {
        AdmissionPassSigner other = new AdmissionPassSigner("k9", "secret-9");
        String token = other.issue("100", 200L, 1L, 1000L, 60_000L);

        assertTrue(signer.verify(token, "100", 200L, 2000L).isEmpty());
        assertFalse(signer.verify("not-base64", "100", 200L, 2000L).isPresent());
    }
}
