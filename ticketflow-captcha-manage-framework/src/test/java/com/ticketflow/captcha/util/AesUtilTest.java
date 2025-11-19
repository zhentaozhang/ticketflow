package com.ticketflow.captcha.util;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

/**
 * AesUtil 测试：验证码坐标与密钥在前后端之间往返的加解密契约。
 * <p>
 * 这层的错误形态是"静默返回原文"——密钥为空时 {@code aesEncrypt} 直接返回明文、
 * {@code aesDecrypt} 直接返回入参，调用方看不出任何异常。所以断言必须同时覆盖
 * "真的加密了" 和 "密文能还原成原文"。
 */
class AesUtilTest {

    private static final String KEY = "0123456789abcdef";

    @Test
    void getKey返回16位密钥() {
        String key = AesUtil.getKey();
        assertEquals(16, key.length());
        // UUID 去掉 4 个连字符后取前 16 位，只可能是十六进制字符
        assertTrue(key.matches("[0-9a-f]{16}"), key);
    }

    @Test
    void getKey每次调用都不同() {
        assertNotEquals(AesUtil.getKey(), AesUtil.getKey());
    }

    @Test
    void 加密结果不等于原文且可还原() throws Exception {
        String plain = "{\"x\":123,\"y\":45}";

        String encrypted = AesUtil.aesEncrypt(plain, KEY);

        assertNotEquals(plain, encrypted, "密钥非空时必须真的加密，不能落回明文");
        // base64 解码再解密的完整往返
        assertEquals(plain, AesUtil.aesDecrypt(encrypted, KEY));
    }

    @Test
    void 同一明文同一密钥加密结果稳定() throws Exception {
        // ECB 无 IV，同输入必须同输出：前端按坐标缓存密文时依赖这一点
        assertEquals(AesUtil.aesEncrypt("abc", KEY), AesUtil.aesEncrypt("abc", KEY));
    }

    @Test
    void 密钥为空时原样返回() throws Exception {
        assertEquals("plain-text", AesUtil.aesEncrypt("plain-text", ""));
        assertEquals("plain-text", AesUtil.aesEncrypt("plain-text", null));
        assertEquals("plain-text", AesUtil.aesEncrypt("plain-text", "   "));
        assertEquals("cipher-text", AesUtil.aesDecrypt("cipher-text", ""));
        assertEquals("cipher-text", AesUtil.aesDecrypt("cipher-text", null));
    }

    @Test
    void 密文为空时解密返回null() throws Exception {
        assertNull(AesUtil.aesDecrypt("", KEY));
        assertNull(AesUtil.aesDecrypt(null, KEY));
    }

    @Test
    void base64编解码往返() {
        byte[] bytes = "验证码 coordinate".getBytes(StandardCharsets.UTF_8);

        String encoded = AesUtil.base64Encode(bytes);

        assertArrayEquals(bytes, AesUtil.base64Decode(encoded));
        assertEquals("验证码 coordinate", new String(AesUtil.base64Decode(encoded), StandardCharsets.UTF_8));
    }

    @Test
    void base64Decode空入参返回null() {
        assertNull(AesUtil.base64Decode(""));
        assertNull(AesUtil.base64Decode(null));
    }

    @Test
    void 用错误密钥解密抛异常而不是返回乱码() {
        String encrypted;
        try {
            encrypted = AesUtil.aesEncrypt("secret", KEY);
        } catch (Exception e) {
            fail("加密不应失败", e);
            return;
        }
        assertThrows(Exception.class, () -> AesUtil.aesDecrypt(encrypted, "ffffffffffffffff"));
    }

    @Test
    void 密钥长度非法时加密抛异常() {
        // AES 只接受 16/24/32 字节密钥；8 字节必须炸出来，而不是静默降级
        assertThrows(Exception.class, () -> AesUtil.aesEncrypt("secret", "short"));
    }

    @Test
    void 加密结果只含base64字符集() throws Exception {
        String encrypted = AesUtil.aesEncrypt("{\"secretKey\":\"abc\",\"x\":1,\"y\":2}", KEY);
        // 能解码说明是合法 base64；不能混入换行或空格
        assertDoesNotThrow(() -> Base64.getDecoder().decode(encrypted));
        assertFalse(encrypted.contains("\n"));
        assertFalse(encrypted.contains(" "));
    }
}
