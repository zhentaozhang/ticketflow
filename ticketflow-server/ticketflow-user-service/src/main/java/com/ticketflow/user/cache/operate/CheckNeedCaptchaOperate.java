package com.ticketflow.user.cache.operate;

import com.ticketflow.initialize.StartupTask;
import com.ticketflow.redis.RedisCache;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scripting.support.ResourceScriptSource;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Lua 脚本桥接：滑动窗口内判断是否需要验证码。
 * 加载 checkNeedCaptcha.lua，统计用户/手机号在时间窗口内的请求频率，
 * 超过阈值返回 true 触发验证码校验
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CheckNeedCaptchaOperate implements StartupTask {
    
    private final RedisCache redisCache;
    private DefaultRedisScript<String> redisScript;
    
    @Override
    public int order() {
        return 1;
    }
    
    @Override
    public void init() {
        try {
            redisScript = new DefaultRedisScript<>();
            redisScript.setScriptSource(new ResourceScriptSource(new ClassPathResource("lua/checkNeedCaptcha.lua")));
            redisScript.setResultType(String.class);
        } catch (Exception e) {
            log.error("redisScript init lua error",e);
        }
    }
    
    /**
     * 执行验证码需求判定 Lua：按时间窗计数或强制开关决定是否需要验证码。
     *
     * @param keys 计数器、时间戳与验证码标记 key
     * @param args 阈值、当前时间、标记 TTL、强制开关
     * @return true 表示需要验证码
     */
    public Boolean checkNeedCaptchaOperate(List<String> keys, String[] args){
        // String[] 直接展开为可变参数，不能包成 List（会被当成单个实参）
        Object object = redisCache.executeScript(redisScript, keys, (Object[]) args);
        return Boolean.parseBoolean((String)object);
    }
}
