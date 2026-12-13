package com.ticketflow.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 票面二维码只允许一种格式：{@code keyId|ticketNo|orderNumber|signature}（4 段）。
 * <p>
 * 这条约束值得一个测试，因为曾经存在过一个 3 段分支（无 keyId、逐个试历史密钥）。
 * 它兼容的是「更早版本发出的票」，而本项目从未上线、出票唯一入口一直产的就是 4 段——
 * 那段分支没有对应的历史数据，只是把可试的密钥数量从 1 放大到 N。
 */
class TicketQrFormatContractTest {

    @Test
    @DisplayName("核销端不再接受 3 段票面")
    void verifyRejectsLegacyThreeSegmentFormat() throws Exception {
        String source = read(TicketService.class);
        assertTrue(!source.contains("verifyLegacy"),
                "TicketService 不应再调用 verifyLegacy：3 段票面从未被产出过，那条分支只会放大可试密钥数量");
        assertTrue(source.contains("parts.length != 4"),
                "核销必须严格要求 4 段票面，否则会重新引入 3 段的宽松解析");
    }

    @Test
    @DisplayName("密钥提供者不再有「逐个试密钥」的兜底")
    void providerHasNoFallbackVerify() throws Exception {
        String source = read(TicketSigningKeyProvider.class);
        assertTrue(!source.contains("verifyLegacy"),
                "验签必须只按二维码自带的 keyId 取那一个密钥");
        assertTrue(!source.contains("legacyFallbackEnabled"),
                "不应保留 legacy 兜底开关：它只在生产之外生效，等于环境相关的验签行为");
    }

    private String read(Class<?> type) throws Exception {
        Path root = Path.of(System.getProperty("basedir", ".")).toAbsolutePath();
        Path source = root.resolve("src/main/java");
        Path file = source.resolve(type.getName().replace('.', '/') + ".java");
        assertTrue(Files.isRegularFile(file), "找不到源码文件: " + file);
        return Files.readString(file, StandardCharsets.UTF_8);
    }
}
