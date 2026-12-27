package com.ticketflow.program.cache.local;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import org.checkerframework.checker.index.qual.NonNegative;
import org.checkerframework.checker.nullness.qual.NonNull;

import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.ToLongFunction;

/**
 * 本地缓存统一模板：容量上限 + 动态 TTL + 线程安全加载 + 主动失效。
 * <p>
 * 各业务缓存只提供 value 类型和“剩余存活秒数”计算函数，避免 5 份重复的 Caffeine 配置。
 * TTL 仍由 {@link LocalCacheTtl} 统一封顶/抖动。
 */
public final class LocalCache<K, V> {

    private final Cache<K, V> cache;

    private LocalCache(Cache<K, V> cache) {
        this.cache = cache;
    }

    /**
     * 按 value 动态计算 TTL（秒），更新/读取不重置过期时间。
     */
    public static <K, V> LocalCache<K, V> expiring(long maximumSize, ToLongFunction<V> ttlSeconds) {
        return new LocalCache<>(Caffeine.newBuilder()
                .maximumSize(maximumSize)
                .expireAfter(new Expiry<K, V>() {
                    @Override
                    public long expireAfterCreate(@NonNull K key, @NonNull V value, long currentTime) {
                        return LocalCacheTtl.capNanos(ttlSeconds.applyAsLong(value));
                    }

                    @Override
                    public long expireAfterUpdate(@NonNull K key, @NonNull V value, long currentTime,
                                                  @NonNegative long currentDuration) {
                        return currentDuration;
                    }

                    @Override
                    public long expireAfterRead(@NonNull K key, @NonNull V value, long currentTime,
                                                @NonNegative long currentDuration) {
                        return currentDuration;
                    }
                })
                .build());
    }

    /**
     * 固定 TTL（秒），用于不依赖业务时间的分类等数据。
     */
    public static <K, V> LocalCache<K, V> fixed(long maximumSize, long ttlSeconds) {
        return new LocalCache<>(Caffeine.newBuilder()
                .maximumSize(maximumSize)
                .expireAfterWrite(ttlSeconds, TimeUnit.SECONDS)
                .build());
    }

    /**
     * 读取缓存，未命中返回 null（不触发加载）。
     */
    public V get(K key) {
        return cache.getIfPresent(key);
    }

    /**
     * 读取缓存，未命中时用 loader 同步加载并写入（同 key 并发加载由 Caffeine 合并）。
     */
    public V get(K key, Function<K, V> loader) {
        return cache.get(key, loader);
    }

    /**
     * 主动失效指定 key。
     */
    public void del(K key) {
        cache.invalidate(key);
    }
}