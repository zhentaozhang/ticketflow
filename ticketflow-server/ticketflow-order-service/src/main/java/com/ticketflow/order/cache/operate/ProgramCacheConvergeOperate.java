package com.ticketflow.order.cache.operate;

import com.ticketflow.redis.RedisCache;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scripting.support.ResourceScriptSource;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Lua 脚本桥接：订单操作后的节目数据原子更新。
 * 加载 OrderProgramDataResolution.lua，以位图为权威执行座位与余票收敛：
 *   支付：avail_bm=0、sold_bm=1、清 owner 并写流水（余票不变）
 *   取消/退款：按实际迁移座位数回补余票、恢复 avail_bm/sold_bm 并清 owner
 *
 * 唯一调用方是 {@link ProgramCacheReverseService}（支付/取消的座位收敛与丢弃订单回滚共用）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProgramCacheConvergeOperate {
    
    private final RedisCache redisCache;
    private DefaultRedisScript redisScript;
    
    @PostConstruct
    public void init(){
        try {
            redisScript = new DefaultRedisScript<>();
            redisScript.setScriptSource(new ResourceScriptSource(new ClassPathResource("lua/OrderProgramDataResolution.lua")));
            redisScript.setResultType(Integer.class);
        } catch (Exception e) {
            log.error("redisScript init lua error",e);
        }
    }
    
    /**
     * 执行座位与余票收敛 Lua（{@code OrderProgramDataResolution.lua}）。
     *
     * @param keys Lua KEYS 列表
     * @param args Lua ARGV 参数
     * @throws IllegalStateException 脚本未成功加载
     */
    public void converge(List<String> keys, Object... args){
        if (redisScript == null) {
            throw new IllegalStateException("OrderProgramDataResolution.lua 未成功加载，无法执行座位收敛");
        }
        redisCache.executeScript(redisScript, keys, args);
    }
}