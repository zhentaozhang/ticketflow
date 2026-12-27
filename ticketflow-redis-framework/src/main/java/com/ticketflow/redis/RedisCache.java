package com.ticketflow.redis;

import org.springframework.data.redis.core.script.RedisScript;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Redis 操作接口（覆盖 String / Hash / List / Set / ZSet 所有常用数据结构）。
 * <p>
 * 特色：
 * get(RedisKeyBuild, Class, Supplier, ttl) — Cache-Aside 模式，
 * 缓存 miss 时自动执行 Supplier 回填并设置过期时间
 * executeScript(script, keys, args) — 执行 Lua 脚本（不暴露底层 RedisTemplate）
 * scan(pattern, count) — 按通配模式扫描 key（SCAN 游标，不阻塞 Redis）
 * <p>
 * 所有 key 统一用 RedisKeyBuild 构建，自动追加环境前缀
 */
public interface RedisCache {

    /**
     * 获取字符串对象
     *
     * @param redisKeyBuild RedisKeyBuild
     * @param clazz         类对象
     * @param <T>           T
     * @return T 普通对象
     */
    <T> T get(RedisKeyBuild redisKeyBuild, Class<T> clazz);

    /**
     * 获取字符串对象(如果缓存中不存在，则执行给定的supplier接口)
     *
     * @param redisKeyBuild RedisKeyBuild
     * @param clazz         类对象
     * @param <T>           T
     * @param supplier      缓存为空时，执行的逻辑
     * @param ttl           过期时间
     * @param timeUnit      时间单位
     * @return T 普通对象
     */
    <T> T get(RedisKeyBuild redisKeyBuild, Class<T> clazz, Supplier<T> supplier, long ttl, TimeUnit timeUnit);


    /**
     * 获取字符串对象, 并且字符串中是集合内容
     *
     * @param redisKeyBuild 缓存key
     * @param clazz         类型
     * @param <T>           指定泛型
     * @return {@code List<T>}
     */
    <T> List<T> getValueIsList(RedisKeyBuild redisKeyBuild, Class<T> clazz);

    /**
     * 获取字符串对象, 并且字符串中是集合内容(如果缓存中不存在，则执行给定的supplier接口)
     *
     * @param redisKeyBuild 缓存key
     * @param clazz         类型
     * @param <T>           指定泛型
     * @param supplier      缓存为空时，执行的逻辑
     * @param ttl           过期时间
     * @param timeUnit      时间单位
     * @return {@code List<T>}
     */
    <T> List<T> getValueIsList(RedisKeyBuild redisKeyBuild, Class<T> clazz, Supplier<List<T>> supplier, long ttl, TimeUnit timeUnit);


    /**
     * 判断key是否存在
     *
     * @param redisKeyBuild redisKeyBuild
     * @return 是否存在 可能为空
     */
    Boolean hasKey(RedisKeyBuild redisKeyBuild);

    /**
     * 批量判断 key 是否存在（pipeline，单次网络往返）。
     * 热路径上替代多次 {@link #hasKey(RedisKeyBuild)}，减少 Redis 往返次数。
     *
     * @param redisKeyBuildList key 集合，返回顺序与入参一致
     * @return 与入参顺序一致的布尔列表
     */
    List<Boolean> hasKeys(Collection<RedisKeyBuild> redisKeyBuildList);

    /**
     * 删除 key。
     *
     * @param redisKeyBuild 缓存 key
     */
    void del(RedisKeyBuild redisKeyBuild);


    /**
     * 批量删除key
     *
     * @param keys key集合
     */
    void del(Collection<RedisKeyBuild> keys);

    /**
     * 异步删除 key（Redis UNLINK），用于座位位图/余票等大 key，
     * 避免 DEL 在大 key 上同步释放内存阻塞 Redis。
     */
    void unlink(Collection<RedisKeyBuild> keys);

    /**
     * 设置缓存
     *
     * @param redisKeyBuild 缓存key
     * @param object        缓存对象
     */
    void set(RedisKeyBuild redisKeyBuild, Object object);

    /**
     * 设置缓存
     *
     * @param redisKeyBuild 缓存key
     * @param object        缓存对象
     * @param ttl           过期时间
     */
    void set(RedisKeyBuild redisKeyBuild, Object object, long ttl);

    /**
     * 设置缓存
     *
     * @param redisKeyBuild 缓存key
     * @param object        缓存对象
     * @param ttl           过期时间
     * @param timeUnit      时间单位
     */
    void set(RedisKeyBuild redisKeyBuild, Object object, long ttl, TimeUnit timeUnit);

    /**
     * 批量写入多个 key（pipeline，单次网络往返），统一设置 TTL。
     */
    void setBatch(Map<RedisKeyBuild, Object> keyValues, long ttl, TimeUnit timeUnit);

    /**
     * 写入原始二进制值（位图等不可 JSON 序列化的数据）。
     */
    void setBytes(RedisKeyBuild redisKeyBuild, byte[] value, long ttl, TimeUnit timeUnit);

    /**
     * 读取原始二进制值；key 不存在返回 null。
     */
    byte[] getBytes(RedisKeyBuild redisKeyBuild);

    /**
     * 如果不存在则设置缓存
     *
     * @param redisKeyBuild 缓存key
     * @param object        缓存对象
     * @param ttl           过期时间
     * @param timeUnit      时间单位
     * @return 是否设置成功
     */
    Boolean setIfAbsent(RedisKeyBuild redisKeyBuild, Object object, long ttl, TimeUnit timeUnit);

    /**
     * 如果不存在则设置缓存
     *
     * @param redisKeyBuild 缓存key
     * @param object        缓存对象
     * @return 是否设置成功
     */
    Boolean setIfAbsent(RedisKeyBuild redisKeyBuild, Object object);


    /** -------------------hash相关操作------------------------- */

    /**
     * 放置一个键值对
     *
     * @param redisKeyBuild hash键
     * @param hashKey       hash key
     * @param value         hash value
     */
    void putHash(RedisKeyBuild redisKeyBuild, String hashKey, Object value);

    /**
     * 放置一个键值对 并设置过期时间
     *
     * @param redisKeyBuild hash键
     * @param hashKey       hash key
     * @param value         hash value
     * @param ttl           过期时间
     */
    void putHash(RedisKeyBuild redisKeyBuild, String hashKey, Object value, long ttl);

    /**
     * 放置一个键值对 并设置过期时间
     *
     * @param redisKeyBuild hash键
     * @param hashKey       hash key
     * @param value         hash value
     * @param ttl           过期时间
     * @param timeUnit      时间单位
     */
    void putHash(RedisKeyBuild redisKeyBuild, String hashKey, Object value, long ttl, TimeUnit timeUnit);

    /**
     * 放入map中所有键值对
     *
     * @param redisKeyBuild key
     * @param map           hash
     */
    void putHash(RedisKeyBuild redisKeyBuild, Map<String, ?> map);

    /**
     * 放入map中所有键值对 并设置过期时间
     *
     * @param redisKeyBuild key
     * @param map           hash
     * @param ttl           过期时间
     */
    void putHash(RedisKeyBuild redisKeyBuild, Map<String, ?> map, long ttl);

    /**
     * 放入 Map 中所有键值对 并设置过期时间和时间单位
     *
     * @param redisKeyBuild key
     * @param map           hash
     * @param ttl           过期时间
     * @param timeUnit      时间单位
     */
    void putHash(RedisKeyBuild redisKeyBuild, Map<String, ?> map, long ttl, TimeUnit timeUnit);


    /**
     * 从 Hash 中获取普通对象
     *
     * @param redisKeyBuild key
     * @param hashKey       hash key
     * @param clazz         类对象
     * @param <T>           T
     * @return 普通对象
     */
    @SuppressWarnings("all")
    <T> T getForHash(RedisKeyBuild redisKeyBuild, String hashKey, Class<T> clazz);


    /**
     * 从 {@code key} 处获取给定 {@code hashKeys} 的值
     *
     * @param redisKeyBuild key
     * @param hashKeys      hashKeys
     * @param clazz         类对象
     * @param <T>           值类型
     * @return 值列表（null 会被过滤）
     */
    <T> List<T> multiGetForHash(RedisKeyBuild redisKeyBuild, List<String> hashKeys, Class<T> clazz);

    /**
     * 批量读取 Hash，保留每个 field 对应的 null 占位。
     * <p>
     * {@link #multiGetForHash(RedisKeyBuild, List, Class)} 会过滤 null，调用方无法判断
     * “座位不存在”和“返回列表被截断”；需要逐座位判断锁定/已售归属的场景必须用本方法。
     *
     * @param redisKeyBuild key
     * @param hashKeys      需要读取的 field 列表
     * @param clazz         值类型
     * @param <T>           泛型
     * @return field -> value；field 不存在时 value 为 null
     */
    <T> Map<String, T> multiGetForHashWithNulls(RedisKeyBuild redisKeyBuild,
                                                 List<String> hashKeys,
                                                 Class<T> clazz);


    /**
     * 谨慎使用！
     * 获取 Hash Key 下所有值，返回值为map
     *
     * @param redisKeyBuild 缓存 key
     * @param clazz         类型
     * @param <T>           泛型
     * @return field 到反序列化值的映射
     */
    <T> Map<String, T> getAllMapForHash(RedisKeyBuild redisKeyBuild, Class<T> clazz);


    /**
     * 删除hash key
     *
     * @param redisKeyBuild 缓存key
     * @param hashKey       hash中key
     * @return 结果
     */
    Long delForHash(RedisKeyBuild redisKeyBuild, String hashKey);

    /**
     * 批量删除hash key
     *
     * @param redisKeyBuild 缓存key
     * @param hashKeys      hash中key
     * @return 结果
     */
    Long delForHash(RedisKeyBuild redisKeyBuild, Collection<String> hashKeys);


    /* ------------------------list相关操作---------------------------- */


    /**
     * List 从左边放入元素
     *
     * @param redisKeyBuild key
     * @param value         value
     * @return 改动行数
     */
    Long leftPushForList(RedisKeyBuild redisKeyBuild, Object value);

    /**
     * List 从右边放入元素。配合 {@code range(0, n)} 使用可形成 FIFO 补偿队列，
     * 避免高频写入时老记录长期排在队尾得不到处理。
     */
    Long rightPushForList(RedisKeyBuild redisKeyBuild, Object value);

    /**
     * 获取列表指定范围内的元素
     *
     * @param redisKeyBuild 缓存key
     * @param start         开始位置, 0是开始位置
     * @param end           结束位置, -1返回所有
     * @param clazz         类型
     * @return 结果
     */
    <T> List<T> rangeForList(RedisKeyBuild redisKeyBuild, long start, long end, Class<T> clazz);


    /**
     * 获取列表长度
     *
     * @param redisKeyBuild 缓存 key
     * @return 列表长度
     */
    Long lenForList(RedisKeyBuild redisKeyBuild);


    /**
     * 从列表中移除与 value 匹配的元素（LREM）
     *
     * @param redisKeyBuild 缓存key
     * @param value         要移除的元素
     * @param count         count &gt; 0 从头移除最多 count 个；count &lt; 0 从尾移除最多 |count| 个；count = 0 移除全部匹配
     * @return 移除的元素个数
     */
    Long removeForList(RedisKeyBuild redisKeyBuild, Object value, long count);

    /**
     * 给 key 设置过期时间。用于补偿队列等临时结构，避免长期积压后无限占用 Redis 内存。
     */
    void expire(RedisKeyBuild redisKeyBuild, long ttl, TimeUnit timeUnit);

    /**
     * 读取 key 的剩余存活时间（秒）。
     * <p>
     * 返回值语义与 Redis TTL 命令一致：{@code -2} key 不存在，{@code -1} 存在但没有过期时间。
     * 用途：判断「这个 key 是不是刚创建」——派生 Hash 的写点需要"新建时补 TTL，已有 TTL 一律不延长"，
     * 否则每次写入都会把整段 Hash 的寿命重置成固定值，长周期演出的数据会提前过期。
     *
     * @param redisKeyBuild key
     * @return 剩余秒数；-1 表示无过期时间；-2 表示 key 不存在
     */
    long ttlSeconds(RedisKeyBuild redisKeyBuild);

    /**
     * 执行 Lua 脚本。
     * <p>
     * 调用方只需要「跑这段脚本、拿返回值」，不需要底层 RedisTemplate：
     * 暴露 Template 会把序列化器、连接工厂、pipeline 这些实现细节漏给业务侧，
     * 也无法在测试里只 mock 脚本执行本身。
     *
     * @param script 脚本（DefaultRedisScript）
     * @param keys   KEYS 列表（集群模式下必须同 slot）
     * @param args   ARGV 列表
     * @param <T>    脚本返回类型
     * @return 脚本返回值
     */
    <T> T executeScript(RedisScript<T> script, List<String> keys, Object... args);

    /**
     * 原子自增并返回自增后的值（INCRBY）。key 不存在时从 0 开始。
     * <p>
     * 用于「失败次数」这类纯计数：比 list/set 更省内存，也比先读后写安全。
     *
     * @param redisKeyBuild key
     * @param delta         增量
     * @return 自增后的值
     */
    Long increment(RedisKeyBuild redisKeyBuild, long delta);

    /**
     * 分批扫描 Hash 的 field/value（HSCAN 游标，不阻塞 Redis）。
     * <p>
     * {@link #getAllMapForHash} 会把整个 Hash 拉进内存：对 {@code PROGRAM_RECORD} 这种
     * 「单节目一 Hash、一单一个 field」的结构，热点节目在售期间能长到几十万 field。
     * 需要逐条判断（而不是整体聚合）的场景必须用本方法。
     *
     * @param redisKeyBuild hash key
     * @param count         每次游标迭代的建议条数
     * @param consumer      逐条消费回调；返回 {@code false} 时停止扫描
     */
    void scanHash(RedisKeyBuild redisKeyBuild, long count, BiPredicate<String, String> consumer);

    /**
     * 按通配模式 SCAN key（用 SCAN 游标而非 KEYS，避免阻塞 Redis）。
     *
     * @param pattern 匹配模式，如 {@code "*ticketflow-d_mai_discard_order_*"}
     * @param count   每次游标迭代的建议条数
     * @return 命中的 key 列表（已解码为 UTF-8 字符串）
     */
    List<String> scan(String pattern, long count);
}
