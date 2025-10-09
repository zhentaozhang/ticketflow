package com.ticketflow.environment;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.util.StreamUtils;

import java.io.IOException;
import java.io.InputStream;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 让 ShardingSphere 的 classpath 分片配置支持环境变量注入。
 * <p>
 * 背景：5.3.2 的 {@code ShardingSphereDriver} 通过 {@code classpath:} / {@code absolutepath:}
 * 直接读取 YAML 字节，{@code YamlEngine} 与 {@code DriverURLProvider} 都不做占位符替换，
 * 所以在分片 YAML 里写 {@code ${MYSQL_HOST:...}} 会被当成字面量传给 Hikari，连错库。
 * <p>
 * 做法：仅在分片 YAML 确实含有 {@code ${...}} 时，用 Spring Environment（覆盖系统环境变量、
 * application.yml、命令行参数等）解析全文，写入仅当前用户可读的临时文件，并把
 * {@code spring.datasource.url} 覆盖为指向该文件的 {@code absolutepath:} URL。
 * 无占位符的配置（local / it）仍走 classpath 加载，不生成临时文件。
 * <p>
 * 生产配置里不加默认值的变量若缺失，解析后会残留占位符；此时直接抛异常中止启动，
 * 避免带着字面量主机名/口令悄悄连到错误的数据源。
 */
public class ShardingSphereConfigEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    private static final Logger LOGGER = System.getLogger(ShardingSphereConfigEnvironmentPostProcessor.class.getName());

    private static final String DATASOURCE_URL_KEY = "spring.datasource.url";
    private static final String CLASSPATH_PREFIX = "jdbc:shardingsphere:classpath:";
    private static final String ABSOLUTE_PATH_PREFIX = "jdbc:shardingsphere:absolutepath:";
    private static final String PROPERTY_SOURCE_NAME = "ticketflowShardingSphereRenderedConfig";
    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{[^{}]*}");

    @Override
    public int getOrder() {
        // 必须排在 ConfigDataEnvironmentPostProcessor 之后，否则读不到 application.yml 的 URL。
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        String url = environment.getProperty(DATASOURCE_URL_KEY);
        if (url == null || !url.startsWith(CLASSPATH_PREFIX)) {
            return;
        }
        String resourcePath = extractResourcePath(url);
        if (resourcePath.isEmpty()) {
            throw new IllegalStateException("ShardingSphere 数据源 URL 未指定分片配置文件：" + url);
        }
        String template = readTemplate(resourcePath);
        if (!PLACEHOLDER.matcher(withoutYamlComments(template)).find()) {
            return;
        }
        String rendered = environment.resolvePlaceholders(template);
        // 注释里出现字面量 ${...}（说明文字/示例）不算配置缺失，不能因此拒绝启动。
        Matcher unresolved = PLACEHOLDER.matcher(withoutYamlComments(rendered));
        if (unresolved.find()) {
            throw new IllegalStateException("ShardingSphere 分片配置 " + resourcePath
                    + " 存在未解析的占位符 " + unresolved.group() + "，拒绝以字面量启动");
        }
        Path renderedFile = writeRenderedFile(resourcePath, rendered);
        environment.getPropertySources().addFirst(new MapPropertySource(PROPERTY_SOURCE_NAME,
                Collections.singletonMap(DATASOURCE_URL_KEY, ABSOLUTE_PATH_PREFIX + renderedFile.toAbsolutePath())));
        LOGGER.log(Level.INFO, () -> "ShardingSphere 分片配置 " + resourcePath + " 已按环境变量渲染到 " + renderedFile);
    }

    /**
     * 去掉 YAML 注释后再查占位符。仅用于「是否需要渲染 / 是否有缺失变量」的判定，
     * 不参与实际渲染，因此口令里含 # 也不会被截断后写进配置文件。
     */
    private static String withoutYamlComments(String content) {
        StringBuilder result = new StringBuilder(content.length());
        for (String line : content.split("\n", -1)) {
            int commentIndex = line.indexOf('#');
            if (commentIndex >= 0 && (commentIndex == 0 || Character.isWhitespace(line.charAt(commentIndex - 1)))) {
                line = line.substring(0, commentIndex);
            }
            result.append(line).append('\n');
        }
        return result.toString();
    }

    private static String extractResourcePath(String url) {
        String path = url.substring(CLASSPATH_PREFIX.length());
        int queryIndex = path.indexOf('?');
        return queryIndex < 0 ? path : path.substring(0, queryIndex);
    }

    private static String readTemplate(String resourcePath) {
        Resource resource = new ClassPathResource(resourcePath);
        try (InputStream inputStream = resource.getInputStream()) {
            return StreamUtils.copyToString(inputStream, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("读取 ShardingSphere 分片配置失败：" + resourcePath, ex);
        }
    }

    private static Path writeRenderedFile(String resourcePath, String content) {
        try {
            Path file = Files.createTempFile("ticketflow-sharding-", ".yaml");
            // 渲染结果含数据库口令，尽量收紧权限；进程退出时清理，异常退出由 tmpdir 清理策略兜底。
            file.toFile().deleteOnExit();
            try {
                Set<PosixFilePermission> ownerOnly =
                        EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
                Files.setPosixFilePermissions(file, ownerOnly);
            } catch (UnsupportedOperationException ex) {
                LOGGER.log(Level.DEBUG, "非 POSIX 文件系统，分片配置临时文件沿用平台默认权限", ex);
            }
            Files.write(file, content.getBytes(StandardCharsets.UTF_8));
            return file;
        } catch (IOException ex) {
            throw new IllegalStateException("写入渲染后的 ShardingSphere 分片配置失败：" + resourcePath, ex);
        }
    }
}
