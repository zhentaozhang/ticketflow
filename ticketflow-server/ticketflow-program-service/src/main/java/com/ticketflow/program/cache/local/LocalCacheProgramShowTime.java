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

    /**
     * 读取缓存的演出时间，未命中时用 loader 加载并写入。
     *
     * @param key 缓存键（programId）
     * @param loader 回源加载函数
     * @return ProgramShowTime
     */
    public ProgramShowTime getCache(String key, Function<String, ProgramShowTime> loader) {
        return localCache.get(key, loader);
    }

    /**
     * 读取缓存的演出时间（未命中返回 null）。
     *
     * @param key 缓存键（programId）
     * @return ProgramShowTime
     */
    public ProgramShowTime getCache(String key) {
        return localCache.get(key);
    }

    /**
     * 失效指定节目的演出时间缓存。
     *
     * @param key 缓存键（programId）
     */
    public void del(String key) {
        localCache.del(key);
    }
}
