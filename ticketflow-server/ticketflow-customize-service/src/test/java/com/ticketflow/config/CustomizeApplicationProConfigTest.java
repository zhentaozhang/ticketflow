package com.ticketflow.config;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 生产 profile 配置的可加载性守卫。
 * <p>
 * 历史问题：{@code application-pro.yml} 的 password 被替换成以 {@code *} 开头的占位串，
 * YAML 会把它当成别名解析并直接抛 ScannerException——pro profile 启动即失败，
 * 且因为本地只跑 local profile，CI 与单测都发现不了。
 */
class CustomizeApplicationProConfigTest {

    @Test
    void applicationProShouldBeValidYamlWithEnvInjectedCredentials() throws Exception {
        Map<String, Object> root = load("application-pro.yml");
        assertNotNull(root, "application-pro.yml 必须存在且能被解析");

        @SuppressWarnings("unchecked")
        Map<String, Object> spring = (Map<String, Object>) root.get("spring");
        assertNotNull(spring, "缺少 spring 节点");
        @SuppressWarnings("unchecked")
        Map<String, Object> datasource = (Map<String, Object>) spring.get("datasource");
        assertNotNull(datasource, "缺少 spring.datasource 节点");

        String password = String.valueOf(datasource.get("password"));
        assertTrue(password.startsWith("${"), "生产口令必须由环境变量注入，实际为: " + password);
        assertTrue(password.contains("MYSQL_PASSWORD"), "生产口令必须来自 MYSQL_PASSWORD，实际为: " + password);

        String url = String.valueOf(datasource.get("url"));
        assertTrue(url.contains("${MYSQL_HOST"), "生产库地址必须由环境变量注入，实际为: " + url);
        assertTrue(url.contains("ticketflow_customize"), "库名必须指向 ticketflow_customize，实际为: " + url);
    }

    private Map<String, Object> load(String resource) throws Exception {
        try (InputStream in = Thread.currentThread().getContextClassLoader().getResourceAsStream(resource)) {
            assertNotNull(in, "classpath 上缺少 " + resource);
            Yaml yaml = new Yaml(new SafeConstructor(new LoaderOptions()));
            return yaml.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }
}