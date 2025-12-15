package com.ticketflow.config;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 接口文档暴露面的配置守卫。
 *
 * <p>背景：{@code InternalTokenFilter} 的放行前缀里包含 {@code /v3/api-docs}、{@code /doc.html}、
 * {@code /knife4j}，而网关是 {@code StripPrefix=2}。于是 {@code GET /ticketflow/order/v3/api-docs}
 * 会直达 order 服务并返回**全部接口定义**，包括刚被内网化的运维端点路径——攻击者拿到这份"地图"
 * 之后，前面所有鉴权收口的价值都会下降。
 *
 * <p>结论是文档必须默认关闭、需要时用 {@code API_DOCS_ENABLED=true} 显式打开。这个测试跨模块扫描
 * 全部 {@code application.yml}，防止以后新增服务时漏配（配置文件的问题用配置断言来防，比人工复查可靠）。
 */
class DocExposureConfigTest {

    private static final String DISABLED_BY_DEFAULT = "${API_DOCS_ENABLED:false}";

    private static final String KNIFE4J_PRODUCTION = "${KNIFE4J_PRODUCTION:true}";

    private static final Pattern MODULE_PATTERN = Pattern.compile("<module>\\s*([^<]+?)\\s*</module>");

    @Test
    @DisplayName("所有服务的接口文档默认关闭，且 knife4j 默认开启生产屏蔽")
    void apiDocsShouldBeDisabledByDefaultEverywhere() throws Exception {
        final List<Path> configs = applicationConfigs();
        // 期望数量从 ticketflow-server/pom.xml 的 <module> 列表推导，而不是写死数字：
        // 增减服务时这个守卫要跟着自动走，否则改 pom 的人还得记得回来改测试，守卫本身就成了噪音。
        final int expectedCount = declaredServiceModules();
        Assertions.assertEquals(expectedCount, configs.size(),
                "ticketflow-server 声明了 " + expectedCount + " 个服务模块，但只扫描到 "
                        + configs.size() + " 个 application.yml，路径推导失败会静默放过所有暴露面");

        final List<String> violations = new ArrayList<>();
        for (final Path config : configs) {
            final Map<String, Object> root = load(config);
            final String service = config.getParent().getParent().getParent().getParent().getFileName().toString();

            final Map<String, Object> springdoc = asMap(root.get("springdoc"));
            if (!springdoc.isEmpty()) {
                check(violations, service, "springdoc.api-docs.enabled", asMap(springdoc.get("api-docs")).get("enabled"));
                check(violations, service, "springdoc.swagger-ui.enabled", asMap(springdoc.get("swagger-ui")).get("enabled"));
            }

            final Map<String, Object> knife4j = asMap(root.get("knife4j"));
            if (!knife4j.isEmpty()) {
                if (knife4j.containsKey("enable")) {
                    check(violations, service, "knife4j.enable", knife4j.get("enable"));
                    check(violations, service, "knife4j.production", knife4j.get("production"));
                } else {
                    check(violations, service, "knife4j.gateway.enabled", asMap(knife4j.get("gateway")).get("enabled"));
                }
            }
        }
        Assertions.assertTrue(violations.isEmpty(), "接口文档默认必须关闭，违规项：" + violations);
    }

    private static void check(final List<String> violations, final String service, final String key, final Object value) {
        if (value == null) {
            violations.add(service + "." + key + " 缺失");
            return;
        }
        final String actual = String.valueOf(value);
        final boolean ok = "knife4j.production".equals(key) ? KNIFE4J_PRODUCTION.equals(actual) : DISABLED_BY_DEFAULT.equals(actual);
        if (!ok) {
            violations.add(service + "." + key + " = " + actual);
        }
    }

    /**
     * ticketflow-server/pom.xml 里声明的服务模块数。
     *
     * <p>用它当期望值，是因为「新增服务却忘了配文档开关」正是这个测试要防的走漏；
     * 期望值写死时，新增服务的人改完 pom 就会被测试拦住——这本来是对的，但删服务时
     * 又会反过来逼人把常量改小，久了大家只会把数字改到测试通过为止。
     * 改成从 pom 推导后，规则变成「每个声明的服务模块都必须有一份 application.yml」，
     * 语义没变松，但不再需要人工同步这个数字。
     */
    private static int declaredServiceModules() throws Exception {
        final Path pom = repositoryRoot().resolve("ticketflow-server").resolve("pom.xml");
        Assertions.assertTrue(Files.isRegularFile(pom), "未找到 ticketflow-server/pom.xml：" + pom);
        final String xml = Files.readString(pom);
        // pom 是 XML，这里只数 <modules> 段里的 <module> 个数。
        // 不引 XML 解析器：这段结构由 Maven 自己保证，正则足够，也不给测试加依赖。
        final int modulesStart = xml.indexOf("<modules>");
        final int modulesEnd = xml.indexOf("</modules>");
        Assertions.assertTrue(modulesStart >= 0 && modulesEnd > modulesStart,
                "ticketflow-server/pom.xml 缺少 <modules> 段");
        final Matcher matcher = MODULE_PATTERN.matcher(xml.substring(modulesStart, modulesEnd));
        int count = 0;
        while (matcher.find()) {
            final Path modulePom = pom.getParent().resolve(matcher.group(1)).resolve("pom.xml");
            if (!Files.isRegularFile(modulePom)) {
                continue;
            }
            // 聚合/父 POM 不承载 application.yml，只统计可启动的服务模块
            if (!Files.readString(modulePom).contains("<packaging>pom</packaging>")) {
                count++;
            }
        }
        return count;
    }

    /**
     * surefire 的工作目录是模块目录，因此从 user.dir 向上找到包含 ticketflow-server 的仓库根。
     */
    private static Path repositoryRoot() {
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath();
        while (current != null && !Files.isDirectory(current.resolve("ticketflow-server"))) {
            current = current.getParent();
        }
        Assertions.assertNotNull(current, "未能从 user.dir 向上定位仓库根目录");
        return current;
    }

    private static List<Path> applicationConfigs() throws Exception {
        final Path root = repositoryRoot();
        try (Stream<Path> stream = Files.walk(root.resolve("ticketflow-server"), 5)) {
            return stream.filter(path -> path.endsWith("src/main/resources/application.yml"))
                    .sorted()
                    .toList();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> load(final Path config) throws Exception {
        try (InputStream in = Files.newInputStream(config)) {
            return new Yaml().load(in);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(final Object value) {
        return value instanceof Map ? (Map<String, Object>) value : Map.of();
    }
}