package com.ticketflow.program.cache.local;

import com.ticketflow.contract.vo.TicketCategoryVo;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.function.Function;

/**
 * 票档本地缓存（Caffeine），固定 TTL 并在 [240s, 300s] 内随机抖动。
 */
@Component
public class LocalCacheTicketCategory {

    private final LocalCache<Long, List<TicketCategoryVo>> localCache;

    public LocalCacheTicketCategory(@Value("${maximumSize:10000}") long maximumSize) {
        this.localCache = LocalCache.expiring(maximumSize,
                value -> LocalCacheTtl.cap(Long.MAX_VALUE));
    }

    public List<TicketCategoryVo> getCache(Long id, Function<Long, List<TicketCategoryVo>> loader) {
        return localCache.get(id, loader);
    }

    public void del(Long id) {
        localCache.del(id);
    }
}
