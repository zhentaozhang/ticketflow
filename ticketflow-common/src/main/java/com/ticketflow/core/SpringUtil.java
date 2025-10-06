package com.ticketflow.core;

import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;

import static com.ticketflow.constant.Constant.DEFAULT_PREFIX_DISTINCTION_NAME;
import static com.ticketflow.constant.Constant.PREFIX_DISTINCTION_NAME;

/**
 * Spring 容器全局持有者。
 * <p>
 * 实现 ApplicationContextInitializer，在容器刷新时保存 ConfigurableApplicationContext 引用。
 * 供非 Spring 管理的类（如工具类、Lua 脚本辅助类）获取 Bean 和配置属性。
 * <p>
 * 关键方法：
 * getPrefixDistinctionName() — 读取 prefix.distinction.name，
 * 用于 Feign 服务名和 Kafka Topic 的命名空间隔离
 * getBean()                  — 按类型/名称获取 Bean
 * <p>
 * 为什么不提供 public setter：持有者只允许容器自己写入（initialize 回调）。
 * 对外暴露 setter 等于允许任意代码在运行期把全局容器换掉，且这个字段是静态可变的，
 * 一旦被误用（例如测试忘清理、两个上下文互相覆盖）只能靠重启恢复。
 * 测试需要替换上下文时，请调用 initialize(ctx)，不要反射写字段。
 */
public class SpringUtil implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    private static volatile ConfigurableApplicationContext configurableApplicationContext;

    /**
     * 前缀环境变量名：初始化时一次性读入，避免每次取前缀都走一遍 Environment 解析
     * （Redis key、Kafka topic、ES 索引名每次请求都会取，是高频路径）。
     */
    private static volatile String prefixDistinctionName = DEFAULT_PREFIX_DISTINCTION_NAME;

    public static String getPrefixDistinctionName() {
        return prefixDistinctionName;
    }

    @Override
    public void initialize(final ConfigurableApplicationContext applicationContext) {
        // 静态字段的写入集中在静态方法里：initialize 只是容器的回调入口，
        // 持有者的状态变更点保持唯一，便于排查"谁换掉了全局上下文"。
        install(applicationContext);
    }

    private static void install(final ConfigurableApplicationContext applicationContext) {
        configurableApplicationContext = applicationContext;
        prefixDistinctionName = resolvePrefixDistinctionName(applicationContext);
    }

    private static String resolvePrefixDistinctionName(final ConfigurableApplicationContext applicationContext) {
        if (applicationContext == null) {
            return DEFAULT_PREFIX_DISTINCTION_NAME;
        }
        Environment environment = applicationContext.getEnvironment();
        return environment.getProperty(PREFIX_DISTINCTION_NAME, DEFAULT_PREFIX_DISTINCTION_NAME);
    }

    public static <T> T getBean(Class<T> requiredType) {
        return configurableApplicationContext.getBean(requiredType);
    }

    public static <T> T getBean(String name, Class<T> requiredType) {
        return configurableApplicationContext.getBean(name, requiredType);
    }
}
