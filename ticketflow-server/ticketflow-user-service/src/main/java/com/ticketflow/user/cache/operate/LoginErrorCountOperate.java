package com.ticketflow.user.cache.operate;

import com.ticketflow.initialize.StartupTask;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scripting.support.ResourceScriptSource;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Lua 脚本桥接：登录失败次数原子累加。
 * 加载 loginErrorCount.lua，将 INCR 与 EXPIRE 合并为一次原子操作，
 * 避免两条独立命令之间 TTL 丢失导致计数永不过期（登录被永久锁定）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LoginErrorCountOperate implements StartupTask {

    private final RedisCache redisCache;
    private DefaultRedisScript<Long> redisScript;

    @Override
    public int order() {
        return 1;
    }

    @Override
    public void init() {
        try {
            redisScript = new DefaultRedisScript<>();
            redisScript.setScriptSource(new ResourceScriptSource(new ClassPathResource("lua/loginErrorCount.lua")));
            redisScript.setResultType(Long.class);
        } catch (Exception e) {
            log.error("redisScript init lua error", e);
        }
    }

    /**
     * 原子累加登录失败次数（首次写入时设置过期时间）。
     *
     * @param key           失败计数 key
     * @param expireSeconds 过期时间（秒）
     * @return 累加后的计数
     */
    public Long loginErrorCount(RedisKeyBuild key, long expireSeconds) {
        Object result = redisCache.executeScript(redisScript, List.of(key.getRelKey()), String.valueOf(expireSeconds));
        return result == null ? 0L : Long.parseLong(String.valueOf(result));
    }
}
