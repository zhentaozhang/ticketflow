package com.ticketflow.cache;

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
 * Lua 脚本桥接：节目数据编辑后的原子 Redis 更新。
 * 加载 programDataResolution.lua，在 Redis 中执行 HINCRBY 恢复余票 +
 * HDEL 删除旧座位 + HMSET 写入新座位的原子操作。
 *
 * 被 ProgramOrderService.rollbackProgramCache() 在订单回滚/取消链路调用。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProgramCacheRollbackOperate {
    
    private final RedisCache redisCache;
    private DefaultRedisScript redisScript;
    
    /**
     * 加载 Lua 脚本 programDataResolution.lua。
     * 该脚本原子执行：HINCRBY 恢复/扣减余票 → HDEL 删除旧座位 → HMSET 写入新座位。
     */
    @PostConstruct
    public void init(){
        try {
            redisScript = new DefaultRedisScript<>();
            redisScript.setScriptSource(new ResourceScriptSource(new ClassPathResource("lua/programDataResolution.lua")));
            redisScript.setResultType(Integer.class);
        } catch (Exception e) {
            log.error("redisScript init lua error",e);
        }
    }
    
    /**
     * 执行节目数据编辑的 Lua 脚本（后台修改节目数据时调用）。
     * <p>
     * 返回值是「实际迁移的座位数」：取消/回滚分支下 0 表示一个座位都没动
     * （例如座位已不属于本单、owner 已被清掉）。调用方必须区分这一点，
     * 否则"回滚被完整跳过"会被当成"回滚成功"，余票与座位就停在错误状态且无人发现。
     *
     * @param keys Redis key 列表（节目座位/余票 Hash key）
     * @param args Lua 脚本参数（新座位数据、余票变化量等）
     * @return 实际迁移的座位数；脚本人不可用或执行异常时返回 -1（与"0 个座位"区分）
     */
    public long programCacheOperate(List<String> keys, String[] args) {
        if (redisScript == null) {
            log.error("programDataResolution.lua 未成功加载，回滚未执行");
            return -1L;
        }
        Object result = redisCache.executeScript(redisScript, keys, args);
        if (!(result instanceof Number number)) {
            log.error("programDataResolution.lua 返回非数值结果 result : {}", result);
            return -1L;
        }
        return number.longValue();
    }
}