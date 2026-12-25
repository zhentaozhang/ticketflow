package com.ticketflow.order.config;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 定时任务规约守卫。
 *
 * <p>背景：Spring Boot 默认 {@code spring.task.scheduling.pool.size=1}，同一服务内所有
 * {@code @Scheduled} 走同一个线程串行执行；而所有 cron 又都写在「第 0 秒」，
 * 多个服务（order/pay/customize）会在同一瞬间一起去扫库、抢连接池。
 *
 * <p>本测试把两条规约固化下来，避免新增任务沿用默认值再次踩坑：
 * <ol>
 *   <li>所有 cron 的秒位必须互不相同（错峰）；</li>
 *   <li>声明了 cron 任务的模块必须显式配置调度线程池，且 {@code size >= 2}。</li>
 * </ol>
 */
class ScheduledTaskStaggerTest {

    private static final Pattern CRON_PATTERN =
            Pattern.compile("@Scheduled\\(\\s*cron\\s*=\\s*\"([^\"]+)\"[^)]*\\)");

    /**
     * 任意 {@code @Scheduled(...)} 注解（含参数列表），用于识别读不到 cron 字面量的写法。
     * <p>
     * 下面两条规约都是靠正则读源码实现的：一旦有人把 cron 写成常量引用
     * （{@code cron = SchedulerConst.X}），秒位就读不到，错峰检查会静默失效。
     * 这种情况必须直接报错，要求改成字面量。
     */
    private static final Pattern SCHEDULED_ANNOTATION_PATTERN =
            Pattern.compile("@Scheduled\\s*\\(([^()]*)\\)", Pattern.DOTALL);

    @Test
    @DisplayName("所有 @Scheduled cron 的秒位互不相同，避免同瞬间一起扫库")
    void cronSecondsShouldBeStaggered() throws IOException {
        Map<String, List<String>> bySecond = new LinkedHashMap<>();
        List<String> scanned = new ArrayList<>();
        List<String> unresolved = new ArrayList<>();

        for (Map.Entry<Path, String> entry : scheduledSources().entrySet()) {
            Path source = entry.getKey();
            String content = entry.getValue();
            Matcher matcher = CRON_PATTERN.matcher(content);
            while (matcher.find()) {
                String[] fields = matcher.group(1).trim().split("\\s+");
                Assertions.assertEquals(6, fields.length,
                        source + " 的 cron 不是 6 段表达式：" + matcher.group(1));
                bySecond.computeIfAbsent(fields[0], key -> new ArrayList<>())
                        .add(moduleOf(source) + "/" + source.getFileName());
                scanned.add(source.getFileName() + " -> " + matcher.group(1));
            }
            collectUnresolvableCrons(content, source, unresolved);
        }

        Assertions.assertTrue(unresolved.isEmpty(),
                "以下 @Scheduled 的 cron 不是字面量，错峰检查读不到秒位：请改成字面量，"
                        + "否则它会绕过本护栏：" + unresolved);
        Assertions.assertTrue(scanned.size() >= 8,
                "只扫到 " + scanned.size() + " 个 cron 表达式，仓库结构可能变了：" + scanned);

        List<String> collisions = new ArrayList<>();
        bySecond.forEach((second, owners) -> {
            if (owners.size() > 1) {
                collisions.add("秒位 " + second + " 被多个任务共用：" + owners);
            }
        });
        Assertions.assertTrue(collisions.isEmpty(),
                "定时任务没有错峰，会在同一瞬间并发扫库：" + collisions);
    }

    @Test
    @DisplayName("声明了 cron 任务的模块必须显式配置调度线程池且 size >= 2")
    void modulesWithCronTasksShouldConfigureSchedulerPool() throws IOException {
        List<String> offenders = new ArrayList<>();

        for (String module : modulesWithCronTasks()) {
            Path yml = repoRoot().resolve("ticketflow-server").resolve(module)
                    .resolve("src/main/resources/application.yml");
            Assertions.assertTrue(Files.exists(yml), "缺少配置文件：" + yml);
            int size = schedulerPoolSize(Files.readString(yml, StandardCharsets.UTF_8));
            if (size < 2) {
                offenders.add(module + " 的 spring.task.scheduling.pool.size=" + size);
            }
        }

        Assertions.assertTrue(offenders.isEmpty(),
                "以下模块依赖了默认的单线程调度池，一个慢任务会阻塞同服务其它定时任务：" + offenders);
    }

    /** 全量源码 + 内容只扫一次：两个用例走的是同一批文件，重复 walk/重复读盘没有价值。 */
    private static Map<Path, String> cachedSources;

    private static Map<Path, String> scheduledSources() throws IOException {
        if (cachedSources != null) {
            return cachedSources;
        }
        Path modules = repoRoot().resolve("ticketflow-server");
        Map<Path, String> sources = new LinkedHashMap<>();
        try (Stream<Path> stream = Files.walk(modules, 12)) {
            List<Path> files = stream.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> path.toString().contains("/src/main/java/"))
                    .toList();
            for (Path file : files) {
                sources.put(file, Files.readString(file, StandardCharsets.UTF_8));
            }
        }
        Assertions.assertFalse(sources.isEmpty(), "在 " + modules + " 下没有找到 Java 源码");
        cachedSources = sources;
        return sources;
    }

    /**
     * 登记"声明了 cron 但不是字面量"的注解：这类写法读不到秒位，会绕过错峰检查。
     */
    private void collectUnresolvableCrons(String content, Path source, List<String> unresolved) {
        Matcher matcher = SCHEDULED_ANNOTATION_PATTERN.matcher(content);
        while (matcher.find()) {
            String arguments = matcher.group(1);
            if (arguments.contains("cron") && !CRON_PATTERN.matcher(matcher.group()).find()) {
                unresolved.add(moduleOf(source) + "/" + source.getFileName() + " → "
                        + matcher.group().replaceAll("\\s+", " "));
            }
        }
    }

    private List<String> modulesWithCronTasks() throws IOException {
        List<String> modules = new ArrayList<>();
        for (Map.Entry<Path, String> entry : scheduledSources().entrySet()) {
            Path source = entry.getKey();
            String module = moduleOf(source);
            if (CRON_PATTERN.matcher(entry.getValue()).find() && !modules.contains(module)) {
                modules.add(module);
            }
        }
        Assertions.assertFalse(modules.isEmpty(), "没有找到任何 cron 任务");
        return modules;
    }

    /**
     * 从 spring.task.scheduling 段里取 pool.size，取不到返回 -1（视为未配置）。
     */
    private int schedulerPoolSize(String yaml) {
        int scheduling = yaml.indexOf("scheduling:");
        if (scheduling < 0) {
            return -1;
        }
        String tail = yaml.substring(scheduling);
        Matcher matcher = Pattern.compile("pool:\\s*\\n\\s*size:\\s*(\\d+)").matcher(tail);
        if (matcher.find()) {
            return Integer.parseInt(matcher.group(1));
        }
        return -1;
    }

    private static String moduleOf(Path source) {
        Path relative = repoRoot().resolve("ticketflow-server").relativize(source);
        return relative.getName(0).toString();
    }

    private static Path repoRoot() {
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath();
        while (current != null) {
            if (Files.isDirectory(current.resolve("ticketflow-server"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("从 " + System.getProperty("user.dir") + " 向上没找到仓库根（含 ticketflow-server）");
    }
}