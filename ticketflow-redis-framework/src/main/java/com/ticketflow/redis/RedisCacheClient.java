package com.ticketflow.redis;

import com.alibaba.fastjson.JSON;
import com.ticketflow.concurrency.SingleFlight;
import com.ticketflow.util.StringUtil;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;

import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.scripting.support.ResourceScriptSource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BiPredicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * RedisCache 接口实现。
 * 所有操作基于 FastJSON 序列化/反序列化。
 * Lua 脚本走 executeScript()，key 扫描走 scan()，底层 Template 不出模块。
 */
@Slf4j
@AllArgsConstructor
public class RedisCacheClient implements RedisCache {

    /**
     * TTL 非法（0 或负数）时的兜底有效期（秒）。
     * <p>
     * Redis 没有"有效期 0"这种语义：{@code SET key v EX 0} 直接报
     * {@code ERR invalid expire time}，{@code EXPIRE key 0} 会立即删除整个 key。
     * 上游 TTL 由业务截止时间算出，演出已过去或时间字段缺失时都可能得到 0，
     * 若原样透传就会把"参数错误"变成"接口 500"或"缓存永远建不起来"。
     * 这里统一回退为 5 分钟，让调用方拿到可用结果并留下告警日志。
     */
    private static final long FALLBACK_TTL_SECONDS = 300L;

    /**
     * 空值缓存标记：DB 回源结果为空时写入该标记，短 TTL 防缓存穿透。
     * 使用含不可见控制字符的哨兵字符串，业务真实值几乎不可能与之相等；
     * 命中该标记时视为 null 返回，不会与正常 String 值混淆。
     */
    private static final String NULL_CACHE_MARKER = "\u0000TICKETFLOW_NULL_CACHE\u0000";

    /**
     * 空值缓存的 TTL（秒）：与 list 空值缓存一致，短 TTL 快速收敛、又不至于放大量穿透到 DB。
     */
    private static final long NULL_CACHE_TTL_SECONDS = 30L;

    private StringRedisTemplate redisTemplate;

    /**
     * Hash 单字段写入并原子设置过期时间的 Lua 脚本（见 putHashWithExpire.lua），
     * 消除 HSET + EXPIRE 两步非原子导致的 key 无 TTL 残留问题。
     * 声明为 static final：避免被 @AllArgsConstructor 纳入构造参数而破坏
     * RedisCacheAutoConfig 里的 new RedisCacheClient(stringRedisTemplate)。
     */
    private static final DefaultRedisScript<Long> PUT_HASH_WITH_EXPIRE_SCRIPT = buildPutHashWithExpireScript();
    private static final DefaultRedisScript<Long> PUT_HASH_MAP_WITH_EXPIRE_SCRIPT =
            buildPutHashMapWithExpireScript();

    @Override
    public <T> T get(RedisKeyBuild redisKeyBuild, Class<T> clazz) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        String key = redisKeyBuild.getRelKey();
        String cachedValue = redisTemplate.opsForValue().get(key);
        if (String.class.isAssignableFrom(clazz)) {
            return (T) cachedValue;
        }
        return getComplex(cachedValue, clazz);
    }

    // Cache-Aside 模式：先查缓存，miss 则执行 supplier 从 DB 加载 → 回填设置 TTL
    /**
     * Cache-Aside 读取：缓存未命中时执行 supplier 回源并回填 TTL；空结果写入短 TTL 空值标记防穿透，
     * 同 key 并发回源由 SingleFlight 合并。
     */
    public <T> T get(RedisKeyBuild redisKeyBuild, Class<T> clazz, Supplier<T> supplier, long ttl, TimeUnit timeUnit) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        String key = redisKeyBuild.getRelKey();
        // 命中空值缓存标记：直接返回 null，不再回源 DB（防穿透）
        String cachedValue = redisTemplate.opsForValue().get(key);
        if (NULL_CACHE_MARKER.equals(cachedValue)) {
            return null;
        }
        if (cachedValue != null) {
            if (String.class.isAssignableFrom(clazz)) {
                return (T) cachedValue;
            }
            T parsed = getComplex(cachedValue, clazz);
            if (parsed != null) {
                return parsed;
            }
        }
        // 缓存 miss：用 SingleFlight 合并同 key 并发回源，消除击穿风暴；DB 结果为空则写空值标记
        return SingleFlight.executeGlobal(key, () -> {
            // 双重检查：等待合并期间可能已被其他线程回填（含空值标记）
            String now = redisTemplate.opsForValue().get(key);
            if (NULL_CACHE_MARKER.equals(now)) {
                return null;
            }
            if (now != null) {
                if (String.class.isAssignableFrom(clazz)) {
                    return (T) now;
                }
                T nowParsed = getComplex(now, clazz);
                if (nowParsed != null) {
                    return nowParsed;
                }
            }
            T t = supplier.get();
            if (CacheUtil.isEmpty(t)) {
                // DB 也没有 → 写空值标记，短 TTL 防穿透（穿透仅靠外层布隆，这里补一层兜底）
                redisTemplate.opsForValue().set(key, NULL_CACHE_MARKER, NULL_CACHE_TTL_SECONDS, TimeUnit.SECONDS);
                return null;
            }
            set(redisKeyBuild, t, ttl, timeUnit);
            return t;
        });
    }

    @Override
    public <T> List<T> getValueIsList(RedisKeyBuild redisKeyBuild, Class<T> clazz) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        String key = redisKeyBuild.getRelKey();
        String valueStr = redisTemplate.opsForValue().get(key);
        if (StringUtil.isEmpty(valueStr)) {
            return new ArrayList<>();
        }
        return JSON.parseArray(valueStr, clazz);
    }

    @Override
    public <T> List<T> getValueIsList(RedisKeyBuild redisKeyBuild, Class<T> clazz, Supplier<List<T>> supplier, long ttl, TimeUnit timeUnit) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        String key = redisKeyBuild.getRelKey();
        String valueStr = redisTemplate.opsForValue().get(key);
        if (!CacheUtil.isEmpty(valueStr)) {
            return JSON.parseArray(valueStr, clazz);
        }
        return SingleFlight.executeGlobal(key, () -> {
            String nowStr = redisTemplate.opsForValue().get(key);
            if (!CacheUtil.isEmpty(nowStr)) {
                return JSON.parseArray(nowStr, clazz);
            }
            List<T> tList = supplier.get();
            if (CacheUtil.isEmpty(tList)) {
                // 空结果也缓存，但 TTL 压到 10~60 秒：挡住"不存在的 key 被反复回源"，
                // 又不至于让刚写入的数据长时间不可见。
                long emptyTtlSeconds = Math.max(10L, Math.min(timeUnit.toSeconds(ttl), 60L));
                set(redisKeyBuild, Collections.emptyList(), emptyTtlSeconds, TimeUnit.SECONDS);
                return Collections.emptyList();
            }
            set(redisKeyBuild, tList, ttl, timeUnit);
            return tList;
        });
    }


    @Override
    public Boolean hasKey(RedisKeyBuild redisKeyBuild) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        String key = redisKeyBuild.getRelKey();
        return redisTemplate.hasKey(key);
    }

    @Override
    public List<Boolean> hasKeys(Collection<RedisKeyBuild> redisKeyBuildList) {
        CacheUtil.checkNotEmpty(redisKeyBuildList);
        List<RedisKeyBuild> keyList = new ArrayList<>(redisKeyBuildList);
        // 用 pipeline 把 N 次 EXISTS 合并成一次网络往返，结果顺序与命令下发顺序一致
        List<Object> results = redisTemplate.executePipelined((RedisCallback<Object>) connection -> {
            for (RedisKeyBuild keyBuild : keyList) {
                connection.keyCommands().exists(keyBuild.getRelKey().getBytes(StandardCharsets.UTF_8));
            }
            return null;
        });
        List<Boolean> existsList = new ArrayList<>(results.size());
        for (Object result : results) {
            existsList.add(isExistsTrue(result));
        }
        return existsList;
    }

    /**
     * 判断 pipeline 里单条 EXISTS 的结果是否为「存在」。
     * <p>
     * 不能只写 {@code Boolean.TRUE.equals(result)}：{@code RedisKeyCommands} 有两个重载——
     * {@code default Boolean exists(byte[])} 与 {@code Long exists(byte[]...)}。
     * pipeline 只把命令下发、不解析返回，取回的是 Lettuce 的原始应答，
     * 即 <b>{@code Long}</b>（1/0），永远不满足 {@code Boolean.TRUE.equals(...)}。
     * 只判 {@code Boolean.TRUE.equals(...)} 会让本方法恒返回全 false：调用方
     * {@code OrderService.ensureTicketCategoryCache}
     * 因此每单都误判「缓存未预热」，座位全量回源 + 余票每单取一次分布式读锁（冷缓存场景下
     * 单票档 6591 次 d_ticket_category 回源，引发缓存读锁超时 / 分布式锁加锁失败）。
     * <p>
     * 这里同时兼容 {@code Number} 与 {@code Boolean} 两种应答形态。
     */
    private static boolean isExistsTrue(Object result) {
        if (result instanceof Number number) {
            return number.longValue() > 0L;
        }
        return Boolean.TRUE.equals(result);
    }

    @Override
    public void set(RedisKeyBuild redisKeyBuild, Object object) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        String key = redisKeyBuild.getRelKey();
        String json = object instanceof String ? (String) object : JSON.toJSONString(object);
        redisTemplate.opsForValue().set(key, json);
    }

    @Override
    public void set(RedisKeyBuild redisKeyBuild, Object object, long ttl) {
        set(redisKeyBuild, object, ttl, CacheUtil.DEFAULT_TIME_UNIT);
    }

    @Override
    public void set(RedisKeyBuild redisKeyBuild, Object object, long ttl, TimeUnit timeUnit) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        String key = redisKeyBuild.getRelKey();
        String json = object instanceof String ? (String) object : JSON.toJSONString(object);
        if (ttl <= 0) {
            warnInvalidTtl(key, ttl);
            redisTemplate.opsForValue().set(key, json, FALLBACK_TTL_SECONDS, TimeUnit.SECONDS);
            return;
        }
        redisTemplate.opsForValue().set(key, json, ttl, timeUnit);
    }

    @Override
    public void setBatch(Map<RedisKeyBuild, Object> keyValues, long ttl, TimeUnit timeUnit) {
        if (keyValues == null || keyValues.isEmpty()) {
            return;
        }
        long seconds = ttl <= 0 ? FALLBACK_TTL_SECONDS : timeUnit.toSeconds(ttl);
        if (seconds <= 0) {
            seconds = FALLBACK_TTL_SECONDS;
        }
        final long expireSeconds = seconds;
        List<Map.Entry<RedisKeyBuild, Object>> entries = new ArrayList<>(keyValues.entrySet());
        redisTemplate.executePipelined((RedisCallback<Object>) connection -> {
            for (Map.Entry<RedisKeyBuild, Object> entry : entries) {
                RedisKeyBuild keyBuild = entry.getKey();
                CacheUtil.checkNotBlank(keyBuild);
                String key = keyBuild.getRelKey();
                Object value = entry.getValue();
                String json = value instanceof String ? (String) value : JSON.toJSONString(value);
                connection.stringCommands().setEx(key.getBytes(StandardCharsets.UTF_8), expireSeconds,
                        json.getBytes(StandardCharsets.UTF_8));
            }
            return null;
        });
    }

    @Override
    public void setBytes(RedisKeyBuild redisKeyBuild, byte[] value, long ttl, TimeUnit timeUnit) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        byte[] keyBytes = redisKeyBuild.getRelKey().getBytes(StandardCharsets.UTF_8);
        long seconds = ttl <= 0 ? FALLBACK_TTL_SECONDS : timeUnit.toSeconds(ttl);
        if (seconds <= 0) {
            seconds = FALLBACK_TTL_SECONDS;
        }
        final long expireSeconds = seconds;
        redisTemplate.execute((RedisCallback<Boolean>) connection ->
                connection.stringCommands().setEx(keyBytes, expireSeconds, value));
    }

    @Override
    public byte[] getBytes(RedisKeyBuild redisKeyBuild) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        byte[] keyBytes = redisKeyBuild.getRelKey().getBytes(StandardCharsets.UTF_8);
        return redisTemplate.execute((RedisCallback<byte[]>) connection ->
                connection.stringCommands().get(keyBytes));
    }

    @Override
    public Boolean setIfAbsent(RedisKeyBuild redisKeyBuild, Object object, long ttl, TimeUnit timeUnit) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        String key = redisKeyBuild.getRelKey();
        String json = object instanceof String ? (String) object : JSON.toJSONString(object);
        if (ttl <= 0) {
            warnInvalidTtl(key, ttl);
            return redisTemplate.opsForValue().setIfAbsent(key, json, FALLBACK_TTL_SECONDS, TimeUnit.SECONDS);
        }
        return redisTemplate.opsForValue().setIfAbsent(key, json, ttl, timeUnit);
    }

    @Override
    public Boolean setIfAbsent(RedisKeyBuild redisKeyBuild, Object object) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        String key = redisKeyBuild.getRelKey();
        String json = object instanceof String ? (String) object : JSON.toJSONString(object);
        return redisTemplate.opsForValue().setIfAbsent(key, json);
    }


    @Override
    public void putHash(RedisKeyBuild redisKeyBuild, String hashKey, Object value) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        String key = redisKeyBuild.getRelKey();
        String jsonValue = value instanceof String ? (String) value : JSON.toJSONString(value);
        redisTemplate.opsForHash().put(key, hashKey, jsonValue);
    }

    @Override
    public void putHash(RedisKeyBuild redisKeyBuild, String hashKey, Object value, long ttl) {
        putHash(redisKeyBuild, hashKey, value, ttl, CacheUtil.DEFAULT_TIME_UNIT);
    }

    @Override
    public void putHash(RedisKeyBuild redisKeyBuild, String hashKey, Object value, long ttl, TimeUnit timeUnit) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        String key = redisKeyBuild.getRelKey();
        String jsonValue = value instanceof String ? (String) value : JSON.toJSONString(value);
        long ttlSeconds = ttl <= 0 ? FALLBACK_TTL_SECONDS : timeUnit.toSeconds(ttl);
        if (ttlSeconds <= 0) {
            ttlSeconds = FALLBACK_TTL_SECONDS;
        }
        // HSET + EXPIRE 原子执行：避免两步之间进程中断导致 key 无 TTL 永久残留
        Long result = redisTemplate.execute(PUT_HASH_WITH_EXPIRE_SCRIPT,
                java.util.Collections.singletonList(key), hashKey, jsonValue, String.valueOf(ttlSeconds));
        if (result == null || result != 1L) {
            log.warn("putHash 原子写失败（脚本返回 {}），降级为非原子 HSET+EXPIRE key : {}", result, key);
            redisTemplate.opsForHash().put(key, hashKey, jsonValue);
            redisTemplate.expire(key, ttlSeconds, TimeUnit.SECONDS);
        }
    }

    private static DefaultRedisScript<Long> buildPutHashMapWithExpireScript() {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setScriptSource(new ResourceScriptSource(
                new ClassPathResource("lua/putHashMapWithExpire.lua")));
        script.setResultType(Long.class);
        return script;
    }

    private static DefaultRedisScript<Long> buildPutHashWithExpireScript() {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setScriptSource(new ResourceScriptSource(
                new ClassPathResource("lua/putHashWithExpire.lua")));
        script.setResultType(Long.class);
        return script;
    }

    @Override
    public void putHash(RedisKeyBuild redisKeyBuild, Map<String, ?> map) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        String key = redisKeyBuild.getRelKey();
        Map<String, String> mapForSave = new HashMap<>(map.size());
        map.forEach((hashKey, val) -> {
            String jsonValue = val instanceof String ? (String) val : JSON.toJSONString(val);
            mapForSave.put(hashKey, jsonValue);
        });
        redisTemplate.opsForHash().putAll(key, mapForSave);
    }

    @Override
    public void putHash(RedisKeyBuild redisKeyBuild, Map<String, ?> map, long ttl) {
        putHash(redisKeyBuild, map, ttl, CacheUtil.DEFAULT_TIME_UNIT);
    }

    @Override
    public void putHash(RedisKeyBuild redisKeyBuild, Map<String, ?> map, long ttl, TimeUnit timeUnit) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        if (map == null || map.isEmpty()) {
            return;
        }
        long ttlSeconds = ttl <= 0 ? FALLBACK_TTL_SECONDS : timeUnit.toSeconds(ttl);
        if (ttlSeconds <= 0) {
            ttlSeconds = FALLBACK_TTL_SECONDS;
        }
        String key = redisKeyBuild.getRelKey();
        // HSET 多字段 + EXPIRE 一次脚本执行：拆成两次调用时，进程在中间崩溃会留下
        // 一个写满数据却没有 TTL 的 Hash（永久残留）。
        Object[] args = new Object[map.size() * 2 + 1];
        int index = 0;
        for (Map.Entry<String, ?> entry : map.entrySet()) {
            args[index++] = entry.getKey();
            args[index++] = entry.getValue() instanceof String stringValue
                    ? stringValue : JSON.toJSONString(entry.getValue());
        }
        args[index] = String.valueOf(ttlSeconds);
        Long result = null;
        try {
            result = redisTemplate.execute(PUT_HASH_MAP_WITH_EXPIRE_SCRIPT,
                    java.util.Collections.singletonList(key), args);
        } catch (RuntimeException e) {
            // 脚本执行异常（参数过长、脚本未加载、集群 slot 不符）不能让整批写入直接失败：
            // 调用方是「写座位表/对账记录」这类要么全写要么完全不写的主路径，
            // 抛出会让上层把缓存当不可用。与返回码兜底走同一条降级通道。
            log.warn("putHash 批量原子写抛异常，降级为 HSET + EXPIRE key : {} fields : {}",
                    key, map.size(), e);
        }
        if (result == null || result != 1L) {
            if (result != null) {
                log.warn("putHash 批量原子写失败（脚本返回 {}），降级为 HSET + EXPIRE key : {}", result, key);
            }
            putHash(redisKeyBuild, map);
            redisTemplate.expire(key, ttlSeconds, TimeUnit.SECONDS);
        }
    }

    @Override
    public <T> T getForHash(RedisKeyBuild redisKeyBuild, String hashKey, Class<T> clazz) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        CacheUtil.checkNotBlank(hashKey);
        String key = redisKeyBuild.getRelKey();
        Object o = redisTemplate.opsForHash().get(key, hashKey);
        if (String.class.isAssignableFrom(clazz)) {
            return (T) o;
        }
        return getComplex(o, clazz);
    }

    @Override
    public <T> List<T> multiGetForHash(RedisKeyBuild redisKeyBuild, List<String> hashKeys, Class<T> clazz) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        CacheUtil.checkNotBlank(hashKeys);
        String key = redisKeyBuild.getRelKey();
        List<Object> objHashKeys = new ArrayList<>(hashKeys);
        List<Object> multiGetObj = redisTemplate.opsForHash().multiGet(key, objHashKeys);

        if (CacheUtil.checkRedisListIsEmpty(multiGetObj)) {
            return new ArrayList<>();
        }
        if (String.class.isAssignableFrom(clazz)) {
            return (List<T>) multiGetObj;
        }

        return parseObjects(multiGetObj, clazz);
    }

    @Override
    public <T> Map<String, T> multiGetForHashWithNulls(RedisKeyBuild redisKeyBuild,
                                                        List<String> hashKeys,
                                                        Class<T> clazz) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        CacheUtil.checkNotBlank(hashKeys);
        String key = redisKeyBuild.getRelKey();
        List<Object> multiGetObj = redisTemplate.opsForHash().multiGet(
                key, new ArrayList<>(hashKeys));
        Map<String, T> result = new LinkedHashMap<>(hashKeys.size());
        for (int i = 0; i < hashKeys.size(); i++) {
            Object value = i < multiGetObj.size() ? multiGetObj.get(i) : null;
            if (value == null) {
                result.put(hashKeys.get(i), null);
            } else if (String.class.isAssignableFrom(clazz)) {
                result.put(hashKeys.get(i), (T) value);
            } else {
                result.put(hashKeys.get(i), getComplex(value, clazz));
            }
        }
        return result;
    }

    @Override
    public <T> Map<String, T> getAllMapForHash(RedisKeyBuild redisKeyBuild, Class<T> clazz) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        String key = redisKeyBuild.getRelKey();
        Map<Object, Object> entries = redisTemplate.opsForHash().entries(key);
        Map<String, T> map = new HashMap<>(64);
        entries.forEach((k, v) -> {
            map.put(String.valueOf(k), getComplex(v, clazz));
        });
        return map;
    }

    @Override
    public Long leftPushForList(RedisKeyBuild redisKeyBuild, Object value) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        CacheUtil.checkNotEmpty(value);
        String key = redisKeyBuild.getRelKey();
        String jsonValue = value instanceof String ? (String) value : JSON.toJSONString(value);
        return redisTemplate.opsForList().leftPush(key, jsonValue);
    }

    @Override
    public Long rightPushForList(RedisKeyBuild redisKeyBuild, Object value) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        CacheUtil.checkNotEmpty(value);
        String key = redisKeyBuild.getRelKey();
        String jsonValue = value instanceof String ? (String) value : JSON.toJSONString(value);
        return redisTemplate.opsForList().rightPush(key, jsonValue);
    }

    @Override
    public <T> List<T> rangeForList(RedisKeyBuild redisKeyBuild, long start, long end, Class<T> clazz) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        String key = redisKeyBuild.getRelKey();
        List range = redisTemplate.opsForList().range(key, start, end);
        if (CacheUtil.checkRedisListIsEmpty(range)) {
            return new ArrayList<>();
        }
        return parseObjects(range, clazz);
    }

    @Override
    public Long lenForList(RedisKeyBuild redisKeyBuild) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        String key = redisKeyBuild.getRelKey();
        return redisTemplate.opsForList().size(key);
    }

    @Override
    public Long removeForList(RedisKeyBuild redisKeyBuild, Object value, long count) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        CacheUtil.checkNotEmpty(value);
        String key = redisKeyBuild.getRelKey();
        String jsonValue = value instanceof String ? (String) value : JSON.toJSONString(value);
        Long removed = redisTemplate.opsForList().remove(key, count, jsonValue);
        if (removed != null && removed > 0) {
            return removed;
        }
        // 精确匹配删不到时的兜底：取出元素反序列化后重新序列化，字段顺序/空值处理可能与写入时不同，
        // 导致 LREM 精确匹配失效、元素残留（队列无限增长、每轮重复处理）。
        // 必须逐条读取“原始字符串”，按反序列化对象的相等性定位，再用原始字符串精确删除，保证删除必然生效。
        if (value instanceof String) {
            return Objects.requireNonNullElse(removed, 0L);
        }
        return removeByParsedEquality(key, value, count);
    }

    @Override
    public void expire(RedisKeyBuild redisKeyBuild, long ttl, TimeUnit timeUnit) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        long seconds = ttl <= 0 ? FALLBACK_TTL_SECONDS : timeUnit.toSeconds(ttl);
        if (seconds <= 0) {
            seconds = FALLBACK_TTL_SECONDS;
        }
        redisTemplate.expire(redisKeyBuild.getRelKey(), seconds, TimeUnit.SECONDS);
    }

    @Override
    public long ttlSeconds(RedisKeyBuild redisKeyBuild) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        Long ttl = redisTemplate.getExpire(redisKeyBuild.getRelKey(), TimeUnit.SECONDS);
        return ttl == null ? -2L : ttl;
    }

    /**
     * LREM 未命中时的兜底：逐条反序列化比较，再按原始字符串精确删除。
     * <p>
     * 全量读取 + 逐个解析是 O(N)，只在精确删除失败时才走这条路径，不要当常规删除用。
     */
    private Long removeByParsedEquality(String key, Object value, long count) {
        List<String> rawValues = redisTemplate.opsForList().range(key, 0, -1);
        if (CacheUtil.checkRedisListIsEmpty(rawValues)) {
            return 0L;
        }
        long removed = 0L;
        for (String rawStr : rawValues) {
            if (removed >= count) {
                break;
            }
            if (rawStr == null) {
                continue;
            }
            Object parsed;
            try {
                parsed = JSON.parseObject(rawStr, CacheUtil.buildType(value.getClass()));
            } catch (Exception e) {
                continue;
            }
            if (Objects.equals(parsed, value)) {
                Long removedCount = redisTemplate.opsForList().remove(key, 1, rawStr);
                if (removedCount != null) {
                    removed += removedCount;
                }
            }
        }
        return removed;
    }

    @Override
    public void del(RedisKeyBuild redisKeyBuild) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        String key = redisKeyBuild.getRelKey();
        redisTemplate.delete(key);
    }


    @Override
    public Long delForHash(RedisKeyBuild redisKeyBuild, String hashKey) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        CacheUtil.checkNotBlank(hashKey);
        String key = redisKeyBuild.getRelKey();
        return redisTemplate.opsForHash().delete(key, hashKey);
    }

    @Override
    public Long delForHash(RedisKeyBuild redisKeyBuild, Collection<String> hashKeys) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        CacheUtil.checkNotBlank(hashKeys);
        String key = redisKeyBuild.getRelKey();
        return redisTemplate.opsForHash().delete(key, hashKeys.toArray());
    }

    @Override
    public void del(Collection<RedisKeyBuild> keys) {
        CacheUtil.checkNotEmpty(keys);
        List<String> batchKey = CacheUtil.getBatchKey(keys);
        redisTemplate.delete(batchKey);
    }

    @Override
    public void unlink(Collection<RedisKeyBuild> keys) {
        CacheUtil.checkNotEmpty(keys);
        List<String> batchKey = CacheUtil.getBatchKey(keys);
        redisTemplate.unlink(batchKey);
    }

    private static void warnInvalidTtl(String key, long ttl) {
        log.warn("Redis 有效期非法(<=0)，已回退为 {} 秒 key : {} 原 ttl : {}", FALLBACK_TTL_SECONDS, key, ttl);
    }

    /**
     * 执行 Lua 脚本。底层 Template 不外泄，序列化/连接细节留在本模块内。
     */
    @Override
    public <T> T executeScript(RedisScript<T> script, List<String> keys, Object... args) {
        return redisTemplate.execute(script, keys, args);
    }

    @Override
    public Long increment(RedisKeyBuild redisKeyBuild, long delta) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        return redisTemplate.opsForValue().increment(redisKeyBuild.getRelKey(), delta);
    }

    /**
     * SCAN 扫描 key。不用 KEYS：KEYS 在大 key 空间下会阻塞整个 Redis。
     */
    @Override
    public void scanHash(RedisKeyBuild redisKeyBuild, long count, BiPredicate<String, String> consumer) {
        CacheUtil.checkNotBlank(redisKeyBuild);
        if (consumer == null) {
            throw new IllegalArgumentException("scanHash consumer 不能为空");
        }
        String key = redisKeyBuild.getRelKey();
        redisTemplate.execute((RedisCallback<Void>) connection -> {
            ScanOptions options = ScanOptions.scanOptions().count(Math.max(1L, count)).build();
            try (Cursor<Map.Entry<byte[], byte[]>> cursor = connection.hashCommands().hScan(
                    key.getBytes(StandardCharsets.UTF_8), options)) {
                while (cursor.hasNext()) {
                    Map.Entry<byte[], byte[]> entry = cursor.next();
                    boolean keepGoing = consumer.test(
                            new String(entry.getKey(), StandardCharsets.UTF_8),
                            new String(entry.getValue(), StandardCharsets.UTF_8));
                    if (!keepGoing) {
                        break;
                    }
                }
            }
            return null;
        });
    }

    /**
     * 按通配模式 SCAN key（游标遍历，不阻塞 Redis）。
     *
     * @param pattern 匹配模式（已含环境前缀的完整 key 模式）
     * @param count   每次 SCAN 的建议条数
     * @return 匹配到的 key 列表
     */
    public List<String> scan(String pattern, long count) {
        List<String> matchedKeys = new ArrayList<>();
        redisTemplate.execute((RedisCallback<Void>) connection -> {
            try (Cursor<byte[]> cursor = connection.keyCommands().scan(
                    ScanOptions.scanOptions().match(pattern).count(count).build())) {
                while (cursor.hasNext()) {
                    matchedKeys.add(new String(cursor.next(), StandardCharsets.UTF_8));
                }
            }
            return null;
        });
        return matchedKeys;
    }


    /**
     * 将缓存原始值反序列化为目标类型：String 目标直接转换，其余按 FastJSON 反序列化。
     *
     * @param source 缓存原始值，可为 null
     * @param clazz  目标类型
     * @param <T>    目标类型泛型
     * @return 反序列化结果；source 为 null 或类型不匹配时返回 null
     */
    public <T> T getComplex(Object source, Class<T> clazz) {
        if (source == null) {
            return null;
        }
        if (clazz.isAssignableFrom(String.class)) {
            if (source instanceof String) {
                return (T) source;
            } else {
                return (T) JSON.toJSONString(source);
            }
        }
        return source instanceof String ? JSON.parseObject((String) source, CacheUtil.buildType(clazz)) : null;
    }

    /**
     * 反序列化 List 结果，<b>会丢掉源里的 null 元素</b>，因此返回列表与入参不再按下标对齐。
     * 需要逐元素判断"取到了 / 没取到"的场景用 {@link #multiGetForHashWithNulls}，
     * 否则第 3 个座位不存在时，第 4 个座位会顶到下标 2 上。
     */
    public <T> List<T> parseObjects(List<Object> sources, Class<T> clazz) {
        if (sources == null) {
            return new ArrayList<>();
        }
        if (clazz.isAssignableFrom(String.class)) {
            List<T> resultList = (List<T>) sources.stream()
                    .filter(Objects::nonNull)
                    .map(each -> each instanceof String ? (String) each : JSON.toJSONString(each))
                    .collect(Collectors.toList());
            return resultList;
        }
        List<T> resultList = (List<T>) sources.stream()
                .filter(Objects::nonNull)
                .map(each -> each instanceof String ? JSON.parseObject((String) each, CacheUtil.buildType(clazz)) : null)
                .collect(Collectors.toList());
        return resultList;
    }

    /**
     * Set 版本：没有下标对齐的概念，所以不过滤 null 元素（与 List 版本不同），
     * 非 String 值也会以 null 的形式进入结果集。
     */
    public <T> Set<T> parseObjects(Set<Object> sources, Class<T> clazz) {
        if (sources == null) {
            return new HashSet<>();
        }
        if (clazz.isAssignableFrom(String.class)) {
            Set<T> resultSet = (Set<T>) sources.stream()
                    .map(each -> each instanceof String ? (String) each : JSON.toJSONString(each))
                    .collect(Collectors.toSet());
            return resultSet;
        }
        Set<T> resultSet = (Set<T>) sources.stream()
                .map(each -> each instanceof String ? JSON.parseObject((String) each, CacheUtil.buildType(clazz)) : null)
                .collect(Collectors.toSet());
        return resultSet;
    }

    }
