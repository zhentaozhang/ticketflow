package com.ticketflow.quality;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 注释契约测试——把「注释标准」从约定变成可执行门禁。
 * <p>
 * Checkstyle 只能看到单个文件里的语法结构，管不到跨模块的契约：
 * DTO 字段是否带说明、Lua 脚本头部是否写清 KEYS/ARGV 与返回值、Controller 端点是否有文档。
 * 这四类最容易在后续迭代中悄悄退化，因此用源码扫描固化：
 * <ol>
 *   <li>DTO / VO 字段必须有 {@code @Schema} 或字段注释；</li>
 *   <li>Lua 脚本头部必须声明 KEYS/ARGV 与返回值；</li>
 *   <li>Controller 的 HTTP 端点必须有 {@code @Operation} 或 Javadoc；</li>
 *   <li>所有主代码 public 顶层类型必须有类级 Javadoc。</li>
 * </ol>
 * 失败信息直接列出违规文件与行号，便于按清单补齐。
 */
class JavadocContractTest {

    private static final Pattern FIELD_PATTERN =
            Pattern.compile("^\\s*private\\s+(?!static).*;\\s*$");
    private static final Pattern PUBLIC_TYPE_PATTERN = Pattern.compile(
            "^public\\s+(?:(?:final|abstract|sealed|non-sealed)\\s+)*(?:class|interface|enum|record|@interface)\\s+\\w+");
    private static final Pattern CONTROLLER_MAPPING_PATTERN = Pattern.compile(
            "@(?:Post|Get|Put|Delete|Patch)Mapping[^\\n]*\\n(?:.*\\n){0,3}?\\s*public\\s+[^\\n{;]*\\(");

    @Test
    @DisplayName("DTO / VO 字段必须有 @Schema 或字段注释")
    void dtoAndVoFieldsAreDocumented() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : mainJavaFiles()) {
            String path = file.toString().replace('\\', '/');
            if (!path.contains("/dto/") && !path.contains("/vo/")) {
                continue;
            }
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                if (!FIELD_PATTERN.matcher(line).matches() || line.contains("(")) {
                    continue;
                }
                String window = String.join("\n", lines.subList(Math.max(0, i - 6), i));
                if (!window.contains("@Schema") && !window.contains("/**") && !window.contains("//")) {
                    violations.add(relative(file) + ":" + (i + 1) + " " + line.trim());
                }
            }
        }
        assertTrue(violations.isEmpty(), "以下 DTO/VO 字段缺少 @Schema 或注释：\n" + String.join("\n", violations));
    }

    @Test
    @DisplayName("Lua 脚本头部必须声明 KEYS/ARGV 与返回值")
    void luaScriptsHaveHeader() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : repoFiles()) {
            if (!file.toString().endsWith(".lua")) {
                continue;
            }
            String content = Files.readString(file, StandardCharsets.UTF_8);
            int firstLocal = content.indexOf("\nlocal ");
            String header = firstLocal < 0 ? content : content.substring(0, firstLocal);
            boolean hasKeyDoc = header.contains("KEYS[1]") || header.contains("ARGV[1]");
            boolean hasReturnDoc = header.contains("返回");
            boolean startsWithComment = header.stripLeading().startsWith("--");
            if (!startsWithComment || !hasKeyDoc || !hasReturnDoc) {
                violations.add(relative(file));
            }
        }
        assertTrue(violations.isEmpty(), "以下 Lua 脚本头部缺少 KEYS/ARGV 或返回值说明：\n" + String.join("\n", violations));
    }

    @Test
    @DisplayName("Controller 的 HTTP 端点必须有 @Operation 或 Javadoc")
    void controllerEndpointsAreDocumented() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : mainJavaFiles()) {
            if (!file.getFileName().toString().endsWith("Controller.java")) {
                continue;
            }
            String content = Files.readString(file, StandardCharsets.UTF_8);
            Matcher matcher = CONTROLLER_MAPPING_PATTERN.matcher(content);
            while (matcher.find()) {
                int windowStart = Math.max(0, matcher.start() - 600);
                String window = content.substring(windowStart, matcher.start());
                if (!window.contains("@Operation") && !window.contains("*/")) {
                    int line = content.substring(0, matcher.start()).split("\n", -1).length;
                    violations.add(relative(file) + ":" + line);
                }
            }
        }
        assertTrue(violations.isEmpty(), "以下 Controller 端点缺少 @Operation 或 Javadoc：\n" + String.join("\n", violations));
    }

    @Test
    @DisplayName("主代码 public 顶层类型必须有类级 Javadoc")
    void publicTypesHaveClassJavadoc() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : mainJavaFiles()) {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                if (!PUBLIC_TYPE_PATTERN.matcher(lines.get(i)).find()) {
                    continue;
                }
                if (!hasJavadocAbove(lines, i)) {
                    violations.add(relative(file) + ":" + (i + 1) + " " + lines.get(i).trim());
                }
            }
        }
        assertTrue(violations.isEmpty(), "以下 public 类型缺少类级 Javadoc：\n" + String.join("\n", violations));
    }

    /**
     * 向上跳过空行、注解与注解续行（缩进行）以及 {@code //} 注释，判断是否紧邻 Javadoc 结尾。
     */
    private static boolean hasJavadocAbove(List<String> lines, int typeLineIndex) {
        int k = typeLineIndex - 1;
        while (k >= 0) {
            String line = lines.get(k);
            String trimmed = line.strip();
            if (trimmed.isEmpty()) {
                k--;
                continue;
            }
            if (trimmed.endsWith("*/")) {
                int j = k;
                while (j >= 0 && j > k - 100) {
                    if (lines.get(j).contains("/**")) {
                        return true;
                    }
                    if (lines.get(j).contains("/*") && !lines.get(j).contains("/**")) {
                        return false;
                    }
                    j--;
                }
                return false;
            }
            if (trimmed.startsWith("//") || trimmed.startsWith("@") || line.startsWith(" ") || line.startsWith("\t")) {
                k--;
                continue;
            }
            return false;
        }
        return false;
    }

    private static List<Path> mainJavaFiles() throws IOException {
        List<Path> result = new ArrayList<>();
        for (Path file : repoFiles()) {
            String path = file.toString().replace('\\', '/');
            if (path.contains("/src/main/java/") && path.endsWith(".java")) {
                result.add(file);
            }
        }
        return result;
    }

    private static List<Path> repoFiles() throws IOException {
        Path root = repoRoot();
        try (Stream<Path> stream = Files.walk(root)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(path -> {
                        String p = path.toString().replace('\\', '/');
                        return !p.contains("/target/") && !p.contains("/.git/") && !p.contains("/node_modules/");
                    })
                    .toList();
        }
    }

    private static String relative(Path file) {
        return repoRoot().relativize(file).toString();
    }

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
}
