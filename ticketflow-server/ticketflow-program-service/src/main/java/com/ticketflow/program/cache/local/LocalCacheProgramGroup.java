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

    /**
     * 读取缓存的节目分组，未命中时用 loader 加载并写入。
     *
     * @param key 缓存键（programId）
     * @param loader 回源加载函数
     * @return ProgramGroupVo
     */
    public ProgramGroupVo getCache(String key, Function<String, ProgramGroupVo> loader) {
        return localCache.get(key, loader);
    }

    /**
     * 失效指定节目的分组缓存。
     *
     * @param key 缓存键（programId）
     */
    public void del(String key) {
        localCache.del(key);
    }
}
