package com.ticketflow.program.cache.local;

import com.ticketflow.program.entity.ProgramShowTime;
import com.ticketflow.util.DateUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.function.Function;

/**
 * 节目演出时间本地缓存（Caffeine），按演出开始时间自动过期。
 */
@Component
public class LocalCacheProgramShowTime {

    private final LocalCache<String, ProgramShowTime> localCache;

    public LocalCacheProgramShowTime(@Value("${maximumSize:10000}") long maximumSize) {
        this.localCache = LocalCache.expiring(maximumSize,
                value -> DateUtils.countBetweenSecond(DateUtils.now(), value.getShowTime()));
    }

    public ProgramShowTime getCache(String key, Function<String, ProgramShowTime> loader) {
        return localCache.get(key, loader);
    }

    public ProgramShowTime getCache(String key) {
        return localCache.get(key);
    }

    public void del(String key) {
        localCache.del(key);
    }
}
