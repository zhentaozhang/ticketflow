package com.ticketflow.program.cache.local;

import com.ticketflow.program.entity.ProgramCategory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.function.Function;

/**
 * 节目分类本地缓存（Caffeine），固定 TTL。
 * 分类不在 Redis Stream 的节目失效广播范围内，TTL 是唯一的收敛手段。
 */
@Component
public class LocalCacheProgramCategory {

    private final LocalCache<String, ProgramCategory> localCache;

    public LocalCacheProgramCategory(@Value("${maximumSize:10000}") long maximumSize) {
        this.localCache = LocalCache.expiring(maximumSize,
                value -> LocalCacheTtl.cap(Long.MAX_VALUE));
    }

    /**
     * 读取缓存的节目分类，未命中时用 loader 加载并写入。
     *
     * @param id 分类 id
     * @param loader 回源加载函数
     * @return ProgramCategory
     */
    public ProgramCategory get(String id, Function<String, ProgramCategory> loader) {
        return localCache.get(id, loader);
    }
}
