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
 * <p>
 * 不提供 getBean：全仓没有调用方，而它是让"任意静态代码拿到任意 Bean"的后门，
 * 与本类"不提供 public setter"的理由完全一致。需要 Bean 就用依赖注入。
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

    /**
     * 当前环境前缀（{@code prefix.distinction.name}，未配置时为默认值），
     * 用于 Redis key、Kafka topic、Feign 服务名的命名空间隔离。
     */
    public static String getPrefixDistinctionName() {
        return prefixDistinctionName;
    }

    /**
     * 容器初始化回调：保存上下文并一次性读入环境前缀；仅由 Spring 容器调用，
     * 测试替换上下文也走本方法。
     */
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

}