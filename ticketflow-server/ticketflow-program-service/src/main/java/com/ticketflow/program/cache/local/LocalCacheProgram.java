package com.ticketflow.program.cache.local;

import com.ticketflow.util.DateUtils;
import com.ticketflow.program.vo.ProgramVo;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.function.Function;

/**
 * 节目详情本地缓存（Caffeine）。
 * TTL 取“演出开始时间”和本地缓存上界的较小值。
 */
@Component
public class LocalCacheProgram {

    private final LocalCache<String, ProgramVo> localCache;

    public LocalCacheProgram(@Value("${maximumSize:10000}") long maximumSize) {
        this.localCache = LocalCache.expiring(maximumSize,
                value -> DateUtils.countBetweenSecond(DateUtils.now(), value.getShowTime()));
    }

    /**
     * 读取缓存的节目详情（未命中返回 null）。
     *
     * @param key 缓存键（programId）
     * @return ProgramVo
     */
    public ProgramVo getCache(String key) {
        return localCache.get(key);
    }

    /**
     * 读取缓存的节目详情，未命中时用 loader 加载并写入。
     *
     * @param key 缓存键（programId）
     * @param loader 回源加载函数
     * @return ProgramVo
     */
    public ProgramVo getCache(String key, Function<String, ProgramVo> loader) {
        return localCache.get(key, loader);
    }

    /**
     * 失效指定节目的本地缓存。
     *
     * @param key 缓存键（programId）
     */
    public void del(String key) {
        localCache.del(key);
    }
}
