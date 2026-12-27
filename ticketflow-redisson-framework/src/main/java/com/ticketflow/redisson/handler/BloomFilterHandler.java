package com.ticketflow.redisson.handler;


import com.ticketflow.redisson.config.BloomFilterProperties;
import com.ticketflow.core.SpringUtil;
import org.redisson.api.RBloomFilter;
import org.redisson.api.RedissonClient;


/**
 * Bloom 过滤器封装，用于防止缓存穿透。
 * <p>
 * 使用场景（order-service 创建订单时）：
 * 1. 外层：BloomFilterHandler 快速判断 programId 是否可能有效
 * 2. 中间层：本地 Caffeine 缓存兜底
 * 3. 内层：分布式 Redis 缓存 + RedisKeyBuild 缓存
 * <p>
 * Redisson RBloomFilter 基于 Redisson 的 BitArray 实现，tryInit 不可变——
 * 初始化后容量（expectedInsertions）和误报率（falseProbability）不可修改。
 * 实际元素 count 可动态增减（add / contains）
 */
public class BloomFilterHandler {

    private final RBloomFilter<String> cachePenetrationBloomFilter;

    public BloomFilterHandler(RedissonClient redissonClient, BloomFilterProperties bloomFilterProperties) {
        // key = env前缀 + 配置名（如 "ticketflow-bloom_filter_program"），实现环境隔离
        RBloomFilter<String> cachePenetrationBloomFilter = redissonClient.getBloomFilter(
                SpringUtil.getPrefixDistinctionName() + "-" + bloomFilterProperties.getName());
        // tryInit 仅在 BloomFilter 不存在时初始化，已存在则跳过（不可变更容量/误报率）
        cachePenetrationBloomFilter.tryInit(bloomFilterProperties.getExpectedInsertions(),
                bloomFilterProperties.getFalseProbability());
        this.cachePenetrationBloomFilter = cachePenetrationBloomFilter;
    }

    /**
     * 写入元素（重复写入幂等）。
     *
     * @param data 元素（如 programId / mobile）
     * @return true 表示位图发生了实际变化
     */
    public boolean add(String data) {
        return cachePenetrationBloomFilter.add(data);
    }

    /**
     * 判断元素是否可能存在（false 一定不存在；true 允许假阳性）。
     *
     * @param data 元素
     * @return true 表示可能存在
     */
    public boolean contains(String data) {
        return cachePenetrationBloomFilter.contains(data);
    }

    /**
     * 初始化时配置的预计元素数量（tryInit 后不可变）。
     *
     * @return 预计元素数量
     */
    public long getExpectedInsertions() {
        return cachePenetrationBloomFilter.getExpectedInsertions();
    }

    /**
     * 初始化时配置的误报率（tryInit 后不可变）。
     *
     * @return 误报率（0~1）
     */
    public double getFalseProbability() {
        return cachePenetrationBloomFilter.getFalseProbability();
    }

    /**
     * 过滤器占用的位数组长度（bit 数）。
     *
     * @return 位数组长度
     */
    public long getSize() {
        return cachePenetrationBloomFilter.getSize();
    }

    /**
     * 当前已写入的元素数量估算值（RBloomFilter 内部计数）。
     *
     * @return 已写入元素数量估算
     */
    public long count() {
        return cachePenetrationBloomFilter.count();
    }
}
