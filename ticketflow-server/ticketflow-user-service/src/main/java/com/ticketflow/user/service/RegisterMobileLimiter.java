package com.ticketflow.user.service;

import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.scripting.support.ResourceScriptSource;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 手机号维度的注册频控（Redis 原子计数，单日窗口）。
 * <p>
 * 与 {@link RequestCounter} 的分工：
 * <ul>
 *   <li>{@link RequestCounter} 是"本机每秒请求峰值保护"，不分维度、不跨副本；</li>
 *   <li>本类是"同一手机号一天能注册几次"的业务频控，必须跨副本共享状态。</li>
 * </ul>
 * 不能拿 {@link RequestCounter} 顶替本类：前者是"本机每秒请求峰值保护"，不分维度、不跨副本；
 * 用它当"同一手机号单日注册量"等于手机号维度零限制，而一次营销活动打满每秒阈值时正常用户反而全被拒。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RegisterMobileLimiter {

    /** 计数窗口：单日。 */
    private static final long WINDOW_SECONDS = 86400L;

    private final RedisCache redisCache;

    /** 同一手机号单日允许的注册尝试次数。 */
    @Value("${user.register.mobile-daily-limit:5}")
    private int mobileDailyLimit;

    private RedisScript<Long> script;

    @PostConstruct
    public void init() {
        // 配置错误必须启动失败：limit<=0 时脚本恒返回「拒绝」，全站注册会被拦下，
        // 而错误码是「注册频率过高」，排障方向直接跑偏。
        if (mobileDailyLimit <= 0) {
            throw new IllegalStateException(
                    "user.register.mobile-daily-limit 必须为正数，当前值=" + mobileDailyLimit);
        }
        DefaultRedisScript<Long> redisScript = new DefaultRedisScript<>();
        redisScript.setScriptSource(new ResourceScriptSource(
                new ClassPathResource("lua/registerMobileLimit.lua")));
        redisScript.setResultType(Long.class);
        this.script = redisScript;
    }

    /**
     * 记录一次注册尝试并判断是否超限。
     *
     * @param mobile 手机号
     * @return true = 超限，应拒绝
     */
    public boolean isOverLimit(String mobile) {
        if (mobile == null || mobile.isBlank()) {
            return false;
        }
        try {
            RedisKeyBuild key = RedisKeyBuild.createRedisKey(
                    RedisKeyManage.REGISTER_MOBILE_COUNT, mobile);
            Long allowed = redisCache.executeScript(script, List.of(key.getRelKey()),
                    String.valueOf(mobileDailyLimit), String.valueOf(WINDOW_SECONDS));
            if (allowed == null) {
                // null = 脚本没给出结论（未加载/被降级），与「Redis 不可用」同路径：放行 + 告警。
                // 不能把"不知道"当成"超限"，否则一次缓存抖动会让全站无法注册。
                log.warn("注册手机号频控未返回结论，本次放行 mobile : {}", mobile);
                return false;
            }
            return allowed != 1L;
        } catch (Exception e) {
            // 频控依赖 Redis：不可用时不能因此阻塞注册主流程（注册本身还有唯一键与验证码兜底）
            log.warn("注册手机号频控计数失败，本次放行 mobile : {}", mobile, e);
            return false;
        }
    }
}