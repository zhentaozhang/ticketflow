package com.ticketflow.environment;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.support.SpringFactoriesLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 分片配置渲染器测试：验证「无占位符不动、有占位符渲染、缺必填变量快速失败」三条边界。
 */
class ShardingSphereConfigEnvironmentPostProcessorTest {

    private static final String URL_KEY = "spring.datasource.url";
    private static final String CLASSPATH_PREFIX = "jdbc:shardingsphere:classpath:";
    private static final String ABSOLUTE_PATH_PREFIX = "jdbc:shardingsphere:absolutepath:";

    private final ShardingSphereConfigEnvironmentPostProcessor processor =
            new ShardingSphereConfigEnvironmentPostProcessor();

    @Test
    void 已注册到springFactories且排在配置加载之后() {
        // 只取类名，不实例化：部分 Boot 自带处理器需要 DeferredLogFactory 构造参数
        List<String> names = SpringFactoriesLoader
                .loadFactoryNames(EnvironmentPostProcessor.class, getClass().getClassLoader());

        assertTrue(names.contains(ShardingSphereConfigEnvironmentPostProcessor.class.getName()),
                "未注册到 spring.factories 时，分片配置里的占位符会原样传给 Hikari");
        assertEquals(Ordered.LOWEST_PRECEDENCE, processor.getOrder(),
                "必须排在 ConfigDataEnvironmentPostProcessor 之后，否则读不到 application.yml");
    }

    @Test
    void 无占位符的配置保持原加载方式() {
        String url = CLASSPATH_PREFIX + "shardingsphere-render-plain.yaml";
        StandardEnvironment environment = environment(url, Map.of());

        processor.postProcessEnvironment(environment, null);

        assertEquals(url, environment.getProperty(URL_KEY), "不应改写 classpath URL，也不应生成临时文件");
    }

    @Test
    void 非分片数据源不处理() {
        String url = "jdbc:mysql://127.0.0.1:3306/ticketflow";
        StandardEnvironment environment = environment(url, Map.of());

        processor.postProcessEnvironment(environment, null);

        assertEquals(url, environment.getProperty(URL_KEY));
    }

    @Test
    void 占位符按环境变量渲染并切换为绝对路径() throws IOException {
        StandardEnvironment environment = environment(CLASSPATH_PREFIX + "shardingsphere-render-env.yaml",
                Map.of("TF_TEST_DB_HOST", "db.internal", "TF_TEST_DB_PASSWORD", "s3cret"));

        processor.postProcessEnvironment(environment, null);

        String renderedUrl = environment.getProperty(URL_KEY);
        assertTrue(renderedUrl.startsWith(ABSOLUTE_PATH_PREFIX), "应切换为 absolutepath URL");
        Path renderedFile = Paths.get(renderedUrl.substring(ABSOLUTE_PATH_PREFIX.length()));
        try {
            String content = Files.readString(renderedFile, StandardCharsets.UTF_8);
            assertTrue(content.contains("jdbc:mysql://db.internal:3306/ticketflow_0?useUnicode=true"),
                    "主机应取环境变量，端口应取默认值");
            assertTrue(content.contains("jdbc:mysql://db.internal:3306/ticketflow_1"),
                    "同一模板里的多个数据源都要渲染");
            assertTrue(content.contains("password: \"s3cret\""), "口令应取环境变量");
            assertTrue(content.contains("username: \"root\""), "未注入的用户名应回落到默认值");
            assertTrue(content.contains("ds_$->{0..1}.d_order_$->{0..7}"),
                    "ShardingSphere 行表达式不能被 Spring 占位符解析误伤");
            assertFalse(content.replaceAll("(?m)^#.*$", "").contains("${"),
                    "配置正文不应残留占位符；注释里的说明文字允许保留");
        } finally {
            Files.deleteIfExists(renderedFile);
        }
    }

    @Test
    void 带查询串的URL也能定位配置文件() throws IOException {
        StandardEnvironment environment = environment(
                CLASSPATH_PREFIX + "shardingsphere-render-env.yaml?placeholder=true", Map.of());

        processor.postProcessEnvironment(environment, null);

        String renderedUrl = environment.getProperty(URL_KEY);
        assertTrue(renderedUrl.startsWith(ABSOLUTE_PATH_PREFIX));
        Path renderedFile = Paths.get(renderedUrl.substring(ABSOLUTE_PATH_PREFIX.length()));
        try {
            assertTrue(Files.readString(renderedFile, StandardCharsets.UTF_8)
                    .contains("jdbc:mysql://localhost:3306/ticketflow_0"));
        } finally {
            Files.deleteIfExists(renderedFile);
        }
    }

    @Test
    void 缺少无默认值变量时拒绝启动() {
        StandardEnvironment environment = environment(
                CLASSPATH_PREFIX + "shardingsphere-render-required.yaml", Map.of());

        IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> processor.postProcessEnvironment(environment, null));

        assertTrue(exception.getMessage().contains("TF_TEST_REQUIRED_DB_HOST"),
                "错误信息应指出缺失的变量，便于运维定位");
        assertEquals(CLASSPATH_PREFIX + "shardingsphere-render-required.yaml",
                environment.getProperty(URL_KEY), "失败时不应留下半改写的数据源 URL");
    }

    private static StandardEnvironment environment(String url, Map<String, Object> properties) {
        StandardEnvironment environment = new StandardEnvironment();
        Map<String, Object> values = new HashMap<>(properties);
        values.put(URL_KEY, url);
        environment.getPropertySources().addFirst(new MapPropertySource("test", values));
        return environment;
    }
}
