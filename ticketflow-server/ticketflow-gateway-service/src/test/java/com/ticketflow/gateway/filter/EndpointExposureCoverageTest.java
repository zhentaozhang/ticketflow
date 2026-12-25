package com.ticketflow.gateway.filter;

import com.ticketflow.gateway.config.GatewayProperty;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.util.AntPathMatcher;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 网关端点暴露面全量覆盖契约测试。
 * <p>
 * 扫描 {@code ticketflow-server} 下除 {@code ticketflow-pay-service}（不经网关直接暴露）之外的所有
 * Controller 端点，确保每一个端点都明确归属于以下四类访问控制之一：
 * <ol>
 *   <li>{@link InternalAccessFilter#INTERNAL_PATH_PREFIXES}：内部服务间接口，网关直接 404；</li>
 *   <li>{@link AdminAccessFilter#ADMIN_PATH_PREFIXES}：管理端接口，必须携带 {@code X-Admin-Token}；</li>
 *   <li>{@link GatewayProperty#getCheckTokenPaths()}：面向登录用户，必须校验 token；</li>
 *   <li>显式登记的匿名公开白名单 {@link #PUBLIC_ENDPOINTS}。</li>
 * </ol>
 * 新增任何 Controller 接口若忘了归类，本测试直接失败，防止端点在无鉴权状态下意外裸奔。
 */
class EndpointExposureCoverageTest {

    private static final Pattern CLASS_MAPPING_PATTERN = Pattern.compile(
            "@RequestMapping\\s*\\([^)\"]*\"([^\"]+)\"");

    private static final Pattern METHOD_MAPPING_PATTERN = Pattern.compile(
            "@(?:Get|Post|Put|Delete|Patch|Request)Mapping\\s*\\([^)\"]*\"([^\"]+)\"");

    /**
     * 任意映射注解（含参数列表），用于识别"扫描器读不到路径字面量"的写法。
     * <p>
     * 端点扫描只认字面量路径：一旦有人写 {@code @PostMapping(Paths.ORDER_PAY)} 或
     * {@code @RequestMapping({"/a", "/b"})}，那个端点就既不在 discoveredEndpoints 里、
     * 也不会触发未归类失败——护栏会静默失效。这类写法必须显式报错而不是放过。
     */
    private static final Pattern MAPPING_ANNOTATION_PATTERN = Pattern.compile(
            "@(?:Get|Post|Put|Delete|Patch|Request)Mapping\\b\\s*(\\([^)]*\\))?");

    /**
     * 明确允许匿名访问的公开端点白名单（下游视角路径，已剥离 /ticketflow/{service}）。
     */
    private static final Set<String> PUBLIC_ENDPOINTS = Set.of(
            // 基础地区字典（公共静态数据）
            "/area/selectCityData",
            "/area/selectByIdList",
            "/area/getById",
            "/area/current",
            "/area/hot",
            // 支付宝服务端异步回调（不带用户登录态，由支付宝 RSA2 验签鉴权）
            "/order/alipay/notify",
            // 演出目录、分类、座位图与票档浏览（未登录游客可浏览）
            "/program/category/selectByType",
            "/program/category/selectByParentProgramCategoryId",
            "/program/search",
            "/program/home/list",
            "/program/page",
            "/program/recommend/list",
            "/program/detail",
            "/seat/relate/info",
            "/seat/bitmap",
            "/ticket/category/select/list",
            // 注册/登录入口与登录前滑块验证码
            "/user/captcha/check/need",
            "/user/captcha/get",
            "/user/captcha/verify",
            "/user/register",
            "/user/login"
    );

    @Test
    void everyNonPayServiceEndpointMustBeExplicitlyClassified() throws IOException {
        Path serverDir = locateTicketflowServerDir();
        List<String> unresolvedMappings = new ArrayList<>();
        Set<String> discoveredEndpoints = scanControllerEndpoints(serverDir, unresolvedMappings);
        assertTrue(unresolvedMappings.isEmpty(),
                "以下映射的路径不是字面量，端点扫描无法解析——该端点会在没有归类的情况下绕过本护栏："
                        + unresolvedMappings);
        assertTrue(discoveredEndpoints.size() >= 40,
                "扫描到的非 pay-service 端点数量异常偏少（" + discoveredEndpoints.size() + "），请检查扫描逻辑");

        GatewayProperty gatewayProperty = loadGatewayPropertyDefaults();
        AntPathMatcher antPathMatcher = new AntPathMatcher();

        List<String> uncovered = new ArrayList<>();
        for (String endpoint : discoveredEndpoints) {
            if (isInternalBlocked(endpoint)
                    || isAdminProtected(endpoint)
                    || isTokenProtected(endpoint, gatewayProperty.getCheckTokenPaths(), antPathMatcher)
                    || PUBLIC_ENDPOINTS.contains(endpoint)) {
                continue;
            }
            uncovered.add(endpoint);
        }

        assertTrue(uncovered.isEmpty(),
                "以下 Controller 端点未纳入 InternalAccessFilter / AdminAccessFilter / checkTokenPaths / 公开白名单："
                        + uncovered);
    }

    private static Path locateTicketflowServerDir() {
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve("ticketflow-server");
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("无法从 user.dir=" + System.getProperty("user.dir")
                + " 向上定位 ticketflow-server 目录");
    }

    private static Set<String> scanControllerEndpoints(Path serverDir, List<String> unresolvedMappings)
            throws IOException {
        Set<String> endpoints = new LinkedHashSet<>();
        try (Stream<Path> paths = Files.walk(serverDir)) {
            List<Path> controllerFiles = paths
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith("Controller.java"))
                    .filter(p -> {
                        String normalized = p.toString().replace('\\', '/');
                        return normalized.contains("/src/main/java/")
                                && normalized.contains("/controller/")
                                && !normalized.contains("/ticketflow-pay-service/");
                    })
                    .sorted()
                    .toList();

            for (Path file : controllerFiles) {
                extractEndpointsFromFile(file, endpoints, unresolvedMappings);
            }
        }
        return endpoints;
    }

    private static void extractEndpointsFromFile(Path file, Set<String> endpoints, List<String> unresolvedMappings)
            throws IOException {
        String content = Files.readString(file, StandardCharsets.UTF_8)
                .replaceAll("/\\*[\\s\\S]*?\\*/", "")
                .replaceAll("(?m)//.*$", "");
        int classIdx = content.indexOf("public class ");
        if (classIdx < 0) {
            classIdx = content.indexOf("class ");
        }
        if (classIdx < 0) {
            return;
        }
        String classHeader = content.substring(0, classIdx);
        String classBody = content.substring(classIdx);
        collectUnresolvableMappings(classHeader, file, false, unresolvedMappings);
        collectUnresolvableMappings(classBody, file, true, unresolvedMappings);

        String basePath = "";
        Matcher classMatcher = CLASS_MAPPING_PATTERN.matcher(classHeader);
        if (classMatcher.find()) {
            basePath = classMatcher.group(1);
        }

        Matcher methodMatcher = METHOD_MAPPING_PATTERN.matcher(classBody);
        while (methodMatcher.find()) {
            String methodPath = methodMatcher.group(1);
            endpoints.add(joinPaths(basePath, methodPath));
        }
    }

    /**
     * 把"路径不是字面量"的映射登记下来：数组形式、常量引用、以及方法上不带路径的写法。
     * 类级 {@code @RequestMapping} 允许没有路径（此时方法路径就是完整路径）。
     */
    private static void collectUnresolvableMappings(String section, Path file, boolean methodLevel,
                                                    List<String> unresolvedMappings) {
        Matcher matcher = MAPPING_ANNOTATION_PATTERN.matcher(section);
        while (matcher.find()) {
            String arguments = matcher.group(1);
            if (arguments == null) {
                if (methodLevel) {
                    unresolvedMappings.add(file.getFileName() + " → " + matcher.group()
                            + "（方法上没有路径字面量，端点会重复落到类级路径上而无法被枚举）");
                }
                continue;
            }
            if (arguments.contains("{") || !arguments.contains("\"")) {
                unresolvedMappings.add(file.getFileName() + " → " + matcher.group().replaceAll("\\s+", " ")
                        + "（路径不是字面量，端点扫描会静默漏掉它）");
            }
        }
    }

    private static String joinPaths(String basePath, String methodPath) {
        String normalizedBase = basePath == null ? "" : basePath.trim();
        String normalizedMethod = methodPath == null ? "" : methodPath.trim();
        String combined = normalizedBase + "/" + normalizedMethod;
        combined = combined.replaceAll("/+", "/");
        if (!combined.startsWith("/")) {
            combined = "/" + combined;
        }
        if (combined.length() > 1 && combined.endsWith("/")) {
            combined = combined.substring(0, combined.length() - 1);
        }
        return combined;
    }

    private static boolean isInternalBlocked(String downstreamPath) {
        for (String prefix : InternalAccessFilter.INTERNAL_PATH_PREFIXES) {
            if (downstreamPath.startsWith(prefix)) {
                return true;
            }
            if (prefix.endsWith("/") && downstreamPath.equals(prefix.substring(0, prefix.length() - 1))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAdminProtected(String downstreamPath) {
        for (String prefix : AdminAccessFilter.ADMIN_PATH_PREFIXES) {
            if (downstreamPath.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isTokenProtected(String downstreamPath, String[] checkTokenPaths, AntPathMatcher matcher) {
        String gatewayPath = "/ticketflow/service" + downstreamPath;
        for (String pattern : checkTokenPaths) {
            if (matcher.match(pattern, gatewayPath)) {
                return true;
            }
        }
        return false;
    }

    private static GatewayProperty loadGatewayPropertyDefaults() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(PropertySourcesPlaceholderConfigurer.class);
            context.register(GatewayProperty.class);
            context.refresh();
            return context.getBean(GatewayProperty.class);
        }
    }
}
