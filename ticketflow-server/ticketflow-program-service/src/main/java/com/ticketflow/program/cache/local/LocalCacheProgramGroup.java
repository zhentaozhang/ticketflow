package com.ticketflow.program.cache.local;

import com.ticketflow.util.DateUtils;
import com.ticketflow.contract.vo.ProgramGroupVo;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.function.Function;

/**
 * 节目分组本地缓存（Caffeine），按最近场次时间自动过期。
 */
@Component
public class LocalCacheProgramGroup {

    private final LocalCache<String, ProgramGroupVo> localCache;

    public LocalCacheProgramGroup(@Value("${maximumSize:10000}") long maximumSize) {
        this.localCache = LocalCache.expiring(maximumSize,
                value -> DateUtils.countBetweenSecond(DateUtils.now(), value.getRecentShowTime()));
    }

    public ProgramGroupVo getCache(String key, Function<String, ProgramGroupVo> loader) {
        return localCache.get(key, loader);
    }

    public void del(String key) {
        localCache.del(key);
    }
}
