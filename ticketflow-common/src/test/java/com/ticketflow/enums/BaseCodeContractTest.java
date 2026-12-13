package com.ticketflow.enums;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * 错误码契约测试——「标准」从文档变成可执行约束的地方。
 * <p>
 * 这套编码（{@code MMCCNN}）的价值全在于"能被机检"。没有这七条断言，
 * 三个月后就会退回成流水号：有人加一个 40045、有人把类别写错、有人在 Lua 里写死旧码，
 * 而编译器一句都不会提醒。
 * <p>
 * 七条断言对应七种真实发生过的漂移：
 * <ol>
 *   <li>码值重复（两个人各加一个码、撞号）；</li>
 *   <li>负数/短码残留（老 {@code -1}/{@code -100} 时代遗留）；</li>
 *   <li>模块位与 {@link BaseCode.Module} 声明不一致；</li>
 *   <li>类别位与 {@link BaseCode.Category} 声明不一致（类别是客户端契约，最不能错）；</li>
 *   <li>reason 重复（同语义两个码，历史上 40005/40010 就是这么来的）；</li>
 *   <li>Lua 里写死的码不在枚举里（改编号后只在真跑 Redis 时才炸，{@code mvn test} 覆盖不到）；</li>
 *   <li>业务异常没有 code（会让前端收到 {@code "code":null}）。</li>
 * </ol>
 * 前五条已由 {@link BaseCode} 的构造器与静态块在类加载期守住，这里再做一遍是为了
 * 让"契约被违反"表现为一条可读的测试失败，而不是一个 {@code ExceptionInInitializerError}。
 */
class BaseCodeContractTest {

    /** 仓库文件清单缓存（含 node_modules/target 之外的普通文件），两条全仓扫描共用。 */
    private static List<Path> REPO_FILES;

    /** 仓库根目录：从 target/test-classes 往上找到含 pom.xml 的一层。 */
    private static Path repoRoot() {
        Path current = Path.of("").toAbsolutePath();
        for (int i = 0; i < 6; i++) {
            if (Files.exists(current.resolve("pom.xml")) && Files.isDirectory(current.resolve("ticketflow-server"))) {
                return current;
            }
            if (current.getParent() == null) {
                break;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("找不到仓库根目录（含 pom.xml 与 ticketflow-server 的目录）");
    }

    @Test
    @DisplayName("码值唯一：不允许两个常量共用同一个码")
    void codesAreUnique() {
        Map<Integer, List<String>> byCode = new LinkedHashMap<>();
        for (BaseCode baseCode : BaseCode.values()) {
            byCode.computeIfAbsent(baseCode.getCode(), k -> new ArrayList<>()).add(baseCode.name());
        }
        List<String> duplicated = byCode.entrySet().stream()
                .filter(entry -> entry.getValue().size() > 1)
                .map(entry -> entry.getKey() + " ← " + entry.getValue())
                .toList();
        assertTrue(duplicated.isEmpty(), "存在重复码值：" + duplicated);
    }

    @Test
    @DisplayName("码值形状：成功为 0，其余为 6 位正整数")
    void codeShapeIsStructured() {
        for (BaseCode baseCode : BaseCode.values()) {
            int code = baseCode.getCode();
            if (baseCode == BaseCode.SUCCESS) {
                assertEquals(0, code, "成功码必须是 0");
                continue;
            }
            assertTrue(code > 0, baseCode.name() + " 的码不能为负或零：" + code);
            assertTrue(code >= 100000 && code <= 999999,
                    baseCode.name() + " 的码必须是 6 位 MMCCNN：" + code);
        }
    }

    @Test
    @DisplayName("模块位：码值前两位必须等于声明的 Module")
    void moduleBitsMatchDeclaration() {
        for (BaseCode baseCode : BaseCode.values()) {
            if (baseCode == BaseCode.SUCCESS) {
                assertEquals(BaseCode.Module.NONE, baseCode.getModule(), "成功码的模块必须是 NONE");
                continue;
            }
            int moduleBits = baseCode.getCode() / 10000;
            assertEquals(baseCode.getModule().getCode(), moduleBits,
                    baseCode.name() + " 的模块位与声明不一致：码=" + baseCode.getCode()
                            + " 模块位=" + moduleBits + " 声明=" + baseCode.getModule());
        }
    }

    @Test
    @DisplayName("类别位：码值中间两位必须等于声明的 Category")
    void categoryBitsMatchDeclaration() {
        for (BaseCode baseCode : BaseCode.values()) {
            if (baseCode == BaseCode.SUCCESS) {
                assertEquals(BaseCode.Category.SUCCESS, baseCode.getCategory());
                continue;
            }
            int categoryBits = (baseCode.getCode() / 100) % 100;
            assertEquals(baseCode.getCategory().getCode(), categoryBits,
                    baseCode.name() + " 的类别位与声明不一致：码=" + baseCode.getCode()
                            + " 类别位=" + categoryBits + " 声明=" + baseCode.getCategory());
        }
    }

    @Test
    @DisplayName("reason 唯一：同一语义不允许存在两个码")
    void reasonsAreUnique() {
        Map<String, List<String>> byReason = new LinkedHashMap<>();
        for (BaseCode baseCode : BaseCode.values()) {
            byReason.computeIfAbsent(baseCode.getReason(), k -> new ArrayList<>()).add(baseCode.name());
        }
        List<String> duplicated = byReason.entrySet().stream()
                .filter(entry -> entry.getValue().size() > 1)
                .map(entry -> entry.getKey() + " ← " + entry.getValue())
                .toList();
        assertTrue(duplicated.isEmpty(), "存在重复 reason：" + duplicated);
    }

    @Test
    @DisplayName("类别与重试语义自洽：AUTH 必须可被前端识别为会话失效")
    void authCategoryIsRecognizable() {
        for (BaseCode baseCode : BaseCode.values()) {
            if (baseCode.getCategory() == BaseCode.Category.AUTH) {
                assertTrue(baseCode.isSessionInvalid(),
                        baseCode.name() + " 归为 AUTH 但 isSessionInvalid() 为 false");
                assertFalse(baseCode.isRetryable(), baseCode.name() + " 是会话问题，不应被自动重试");
            }
        }
    }

    @Test
    @DisplayName("可重试派生与既有语义一致：40039/70005 可重试，确定性失败不可重试")
    void retryableDerivationMatchesLegacySemantics() {
        // 历史 NON_RETRYABLE_ORDER_CODES 刻意排除的两项，派生结果必须仍是「可重试」
        assertTrue(BaseCode.CACHE_NOT_READY.isRetryable(),
                "CACHE_NOT_READY 是缓存重建窗口，必须可重试（否则缓存冷启动期间用户丢单）");
        assertTrue(BaseCode.SERVICE_LOCK_FAIL.isRetryable(),
                "SERVICE_LOCK_FAIL 是并发争抢，必须可重试");
        // 确定性失败：重试不改变结果
        assertFalse(BaseCode.SEAT_LOCK.isRetryable(), "座位已锁是确定性失败");
        assertFalse(BaseCode.SEAT_SOLD.isRetryable(), "座位已售是确定性失败");
        assertFalse(BaseCode.ORDER_STATUS_CHANGED.isRetryable(),
                "订单状态被并发改是确定性失败：重试无用，调用方必须按最新状态分流");
        assertFalse(BaseCode.PRICE_ERROR.isRetryable(), "价格不符是参数问题，重试无用");
        assertFalse(BaseCode.TICKET_ALREADY_VERIFIED.isRetryable(), "已核销是幂等成功分支，不是可重试错误");
    }

    @Test
    @DisplayName("Lua 脚本里出现的业务码必须都在 BaseCode 里")
    void luaCodesMustExistInBaseCode() {
        Set<Integer> known = Stream.of(BaseCode.values())
                .map(BaseCode::getCode)
                .collect(Collectors.toCollection(HashSet::new));
        // Lua 侧写法固定为 string.format('{"%s": %d}', 'code', <数字>)
        Pattern pattern = Pattern.compile("'code',\\s*(\\d+)");
        List<String> unknown = new ArrayList<>();
        List<Path> luaFiles = new ArrayList<>();
        for (String module : List.of(
                "ticketflow-server/ticketflow-program-service",
                "ticketflow-server/ticketflow-order-service",
                "ticketflow-server/ticketflow-user-service",
                "ticketflow-server/ticketflow-gateway-service",
                "ticketflow-redis-tool-framework",
                "ticketflow-redisson-framework",
                "ticketflow-id-generator-framework")) {
            Path luaDir = repoRoot().resolve(module).resolve("src/main/resources/lua");
            if (!Files.isDirectory(luaDir)) {
                continue;
            }
            try (Stream<Path> files = Files.walk(luaDir)) {
                files.filter(path -> path.toString().endsWith(".lua")).forEach(luaFiles::add);
            } catch (IOException e) {
                fail("扫描 Lua 目录失败：" + luaDir, e);
            }
        }
        assertFalse(luaFiles.isEmpty(), "没有扫描到任何 Lua 脚本，路径判断可能失效了");
        for (Path luaFile : luaFiles) {
            String content;
            try {
                content = Files.readString(luaFile, StandardCharsets.UTF_8);
            } catch (IOException e) {
                fail("读取 Lua 失败：" + luaFile, e);
                continue;
            }
            Matcher matcher = pattern.matcher(content);
            while (matcher.find()) {
                int code = Integer.parseInt(matcher.group(1));
                if (code != 0 && !known.contains(code)) {
                    unknown.add(luaFile.getFileName() + " → " + code);
                }
            }
        }
        assertTrue(unknown.isEmpty(),
                "Lua 里出现了 BaseCode 中不存在的码（改编号时漏改，只有真跑 Redis 才会炸）：" + unknown);
    }

    /**
     * 仓库文件清单：只 walk 一次，并跳过 node_modules/target 这类纯产物目录。
     * <p>
     * 下面两条扫描规则（异常必须带 code、旧码字面量不得回流）都要遍历全仓，
     * 各走一遍 walk 只是重复 IO——本地 node_modules 有上万个条目，白白遍历。
     */
    private static List<Path> repoFiles() {
        if (REPO_FILES != null) {
            return REPO_FILES;
        }
        List<Path> files = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(repoRoot())) {
            stream.filter(Files::isRegularFile)
                    .filter(path -> {
                        String normalized = path.toString().replace('\\', '/');
                        return !normalized.contains("/node_modules/") && !normalized.contains("/target/");
                    })
                    .forEach(files::add);
        } catch (IOException e) {
            fail("扫描仓库文件失败", e);
        }
        REPO_FILES = files;
        return REPO_FILES;
    }

    @Test
    @DisplayName("业务异常必须带 code：全仓不得存在 new TicketFlowFrameException(\"...\")")
    void businessExceptionsMustCarryCode() {
        Pattern pattern = Pattern.compile("new\\s+TicketFlowFrameException\\s*\\(\\s*\"");
        List<String> offenders = new ArrayList<>();
        for (Path path : repoFiles()) {
            if (!path.toString().endsWith(".java")
                    || path.getFileName().toString().equals("TicketFlowFrameException.java")) {
                continue;
            }
            String content;
            try {
                content = Files.readString(path, StandardCharsets.UTF_8);
            } catch (IOException e) {
                continue;
            }
            Matcher matcher = pattern.matcher(content);
            while (matcher.find()) {
                String relative = repoRoot().relativize(path).toString();
                offenders.add(relative + " :: " + matcher.group().replaceAll("\\s+", " "));
            }
        }
        assertTrue(offenders.isEmpty(),
                "存在不带业务码的异常（前端会收到 code=null）：" + offenders
                        + "\n请改用 BaseCode 常量，或新增一条合适的码。");
    }

    @Test
    @DisplayName("旧编码痕迹清理干净：源码与脚本里不再出现旧码字面量")
    void legacyCodeLiteralsAreGone() {
        // 旧体系里最容易被复制粘贴的几条；出现即说明有地方没改完
        List<String> legacyCodes = List.of("40001", "40002", "40003", "40005", "40010", "40011",
                "40015", "40036", "40037", "40039", "40041", "40044", "50009", "60014", "60031",
                "60032", "10055", "70005", "70100");
        Pattern literalPattern = Pattern.compile(
                "\\b(" + String.join("|", legacyCodes) + ")\\b");
        List<String> offenders = new ArrayList<>();
        List<String> extensions = List.of(".java", ".lua", ".ts", ".vue");
        for (Path path : repoFiles()) {
            if (extensions.stream().noneMatch(path.toString()::endsWith)
                    // 本文件自身就是旧码清单的定义处，跳过
                    || path.getFileName().toString().equals("BaseCodeContractTest.java")) {
                continue;
            }
            String content;
            try {
                content = Files.readString(path, StandardCharsets.UTF_8);
            } catch (IOException e) {
                continue;
            }
            String[] lines = content.split("\\R");
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i];
                // 注释里的历史说明允许保留旧码（例如"旧实现回 40010"），只查代码
                String trimmed = line.trim();
                if (trimmed.startsWith("//") || trimmed.startsWith("*")
                        || trimmed.startsWith("/*") || trimmed.startsWith("--")
                        || trimmed.startsWith("@DisplayName")) {
                    continue;
                }
                Matcher matcher = literalPattern.matcher(line);
                if (matcher.find()) {
                    offenders.add(repoRoot().relativize(path) + ":" + (i + 1)
                            + " → " + matcher.group());
                }
            }
        }
        assertTrue(offenders.isEmpty(), "仍存在旧错误码字面量：" + offenders);
    }

    @Test
    @DisplayName("reason 命名规范：小写点分，三段起")
    void reasonFormatIsDotted() {
        Pattern pattern = Pattern.compile("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*){2,}$");
        // 成功码的 reason 是固定字面量 "ok"，不参与点分校验
        assertEquals("ok", BaseCode.SUCCESS.getReason(), "成功码的 reason 必须是 ok");
        for (BaseCode baseCode : BaseCode.values()) {
            if (baseCode == BaseCode.SUCCESS) {
                continue;
            }
            assertNotNull(baseCode.getReason(), baseCode.name() + " 缺少 reason");
            assertTrue(pattern.matcher(baseCode.getReason()).matches(),
                    baseCode.name() + " 的 reason 不符合「小写点分、至少三段」规范：" + baseCode.getReason());
        }
    }

    @Test
    @DisplayName("错误消息不含校验场景描述（用户不该看到“如果不选座位…”）")
    void messagesDoNotLeakValidationScenarios() {
        for (BaseCode baseCode : BaseCode.values()) {
            String msg = baseCode.getMsg();
            assertFalse(msg.contains("如果"), baseCode.name() + " 的消息把校验场景写进去了：" + msg);
        }
    }
}