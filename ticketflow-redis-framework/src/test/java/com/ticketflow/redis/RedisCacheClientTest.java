package com.ticketflow.redis;

import com.ticketflow.constant.RedisKeyManage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisStringCommands;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * RedisCacheClient 测试：覆盖框架层已知缺陷的回归场景——
 * getValueIsList(5参) 缓存命中返回 null、leftPushForList 的 pivot/队列参数错位。
 */
class RedisCacheClientTest {

    private StringRedisTemplate redisTemplate;
    private ValueOperations<String, String> valueOperations;
    private ListOperations<String, String> listOperations;
    private RedisCacheClient redisCache;
    private static final String TEST_KEY = "ticketflow-d_mai_area_province_list";

    @BeforeEach
    void setUp() {
        redisTemplate = mock(StringRedisTemplate.class);
        valueOperations = mock(ValueOperations.class);
        listOperations = mock(ListOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        redisCache = new RedisCacheClient(redisTemplate);
    }

    @Test
    void getValueIsList_hit_returnsParsedCacheAndSkipsSupplier() {
        when(valueOperations.get(TEST_KEY)).thenReturn("[{\"id\":1},{\"id\":2}]");

        List<TestCacheDto> result = redisCache.getValueIsList(
                RedisKeyBuild.createRedisKey(RedisKeyManage.AREA_PROVINCE_LIST),
                TestCacheDto.class,
                () -> Collections.singletonList(new TestCacheDto(99L)),
                10L, TimeUnit.SECONDS);

        assertEquals(2, result.size());
        assertEquals(1L, result.get(0).getId());
        assertEquals(2L, result.get(1).getId());
        verify(valueOperations, never()).set(any(String.class), any(String.class), anyLong(), any(TimeUnit.class));
    }

    @Test
    void getValueIsList_miss_executesSupplierAndBackfillsCache() {
        when(valueOperations.get(TEST_KEY)).thenReturn(null);
        TestCacheDto dto = new TestCacheDto(1L);

        List<TestCacheDto> result = redisCache.getValueIsList(
                RedisKeyBuild.createRedisKey(RedisKeyManage.AREA_PROVINCE_LIST),
                TestCacheDto.class,
                () -> Collections.singletonList(dto),
                10L, TimeUnit.SECONDS);

        assertEquals(1, result.size());
        assertEquals(1L, result.get(0).getId());
        verify(valueOperations).set(TEST_KEY, "[{\"id\":1}]", 10L, TimeUnit.SECONDS);
    }

    @Test
    void getValueIsList_supplierReturnsEmpty_returnsEmptyListAndCachesAntiPenetration() {
        when(valueOperations.get(TEST_KEY)).thenReturn(null);

        List<TestCacheDto> result = redisCache.getValueIsList(
                RedisKeyBuild.createRedisKey(RedisKeyManage.AREA_PROVINCE_LIST),
                TestCacheDto.class,
                ArrayList::new,
                10L, TimeUnit.SECONDS);

        assertNotNull(result);
        assertTrue(result.isEmpty());
        verify(valueOperations).set(TEST_KEY, "[]", 10L, TimeUnit.SECONDS);
    }

    @Test
    void removeForList_stringValue_passedThroughWithCount() {
        RedisKeyBuild keyBuild = RedisKeyBuild.createRedisKey(RedisKeyManage.AREA_PROVINCE_LIST);
        when(listOperations.remove(TEST_KEY, 1L, "value")).thenReturn(1L);

        Long result = redisCache.removeForList(keyBuild, "value", 1L);

        assertEquals(1L, result);
        verify(listOperations).remove(TEST_KEY, 1L, "value");
    }

    @Test
    void removeForList_objectValue_serializedToJson() {
        RedisKeyBuild keyBuild = RedisKeyBuild.createRedisKey(RedisKeyManage.AREA_PROVINCE_LIST);
        TestCacheDto value = new TestCacheDto(2L);
        when(listOperations.remove(eq(TEST_KEY), eq(0L), any(String.class))).thenReturn(1L);

        Long result = redisCache.removeForList(keyBuild, value, 0L);

        assertEquals(1L, result);
        verify(listOperations).remove(TEST_KEY, 0L, "{\"id\":2}");
    }

    /**
     * pipeline 里 EXISTS 的应答是 Lettuce 的原始 Long（1/0），不是 Boolean。
     * 用 {@code Boolean.TRUE.equals(result)} 对这种应答恒为 false，
     * 让 hasKeys 永远报「全部不存在」——调用方（下单前的缓存就绪探测）因此每单都走
     * 全量座位回源 + 余票分布式读锁，冷缓存时会直接触发缓存读锁超时 / 分布式锁加锁失败。
     */
    @Test
    void hasKeys_pipelineReturnsLong_treatsPositiveAsExists() {
        when(redisTemplate.executePipelined(any(RedisCallback.class)))
                .thenReturn(List.of(1L, 0L, 2L));

        List<Boolean> result = redisCache.hasKeys(List.of(
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_AVAIL_BITMAP, 1L, 2L),
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_SOLD_BITMAP, 1L, 2L),
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_TOPOLOGY, 1L, 2L)));

        assertEquals(List.of(true, false, true), result);
    }

    /**
     * 同时兼容 Boolean 应答：换 Redis 客户端或非 pipeline 降级实现时仍能判对。
     */
    @Test
    void hasKeys_pipelineReturnsBoolean_stillHonoursIt() {
        when(redisTemplate.executePipelined(any(RedisCallback.class)))
                .thenReturn(List.of(Boolean.TRUE, Boolean.FALSE));

        List<Boolean> result = redisCache.hasKeys(List.of(
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_AVAIL_BITMAP, 1L, 2L),
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_SOLD_BITMAP, 1L, 2L)));

        assertEquals(List.of(true, false), result);
    }

    @Test
    void setBatch_usesPipelineWithSingleTtlForAllKeys() {
        RedisConnection connection = mock(RedisConnection.class);
        RedisStringCommands stringCommands = mock(RedisStringCommands.class);
        when(connection.stringCommands()).thenReturn(stringCommands);
        when(redisTemplate.executePipelined(any(RedisCallback.class))).thenReturn(List.of(true, true));
        Map<RedisKeyBuild, Object> keyValues = new LinkedHashMap<>();
        keyValues.put(RedisKeyBuild.createRedisKey(RedisKeyManage.ORDER_MQ, 1001L), "1001");
        keyValues.put(RedisKeyBuild.createRedisKey(RedisKeyManage.ORDER_MQ, 1002L), "1002");

        redisCache.setBatch(keyValues, 10, TimeUnit.MINUTES);

        ArgumentCaptor<RedisCallback> captor = ArgumentCaptor.forClass(RedisCallback.class);
        verify(redisTemplate).executePipelined(captor.capture());
        captor.getValue().doInRedis(connection);
        verify(stringCommands, times(2)).setEx(any(byte[].class), eq(600L), any(byte[].class));
    }

    static class TestCacheDto {
        private Long id;

        public TestCacheDto() {
        }

        public TestCacheDto(Long id) {
            this.id = id;
        }

        public Long getId() {
            return id;
        }

        public void setId(Long id) {
            this.id = id;
        }
    }

    /**
     * 批量 putHash 必须走原子脚本（HSET + EXPIRE 一次执行）。
     * <p>
     * 拆成两次调用时，进程在中间崩溃会留下"写满数据却没有 TTL"的 Hash —— 永久残留。
     * 这条用例守住批量 putHash 不退回两步写法。
     */
    @Test
    void putHashMapWithTtl_usesAtomicScript() {
        // 脚本返回 1 = 原子写成功（不返回 1 会走降级分支）
        when(redisTemplate.execute(any(), any(List.class), any(Object[].class))).thenReturn(1L);

        redisCache.putHash(RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_RECONCILIATION_DIRTY),
                Map.of("1001", "1", "1002", "1"), 600, TimeUnit.SECONDS);

        // 一次脚本执行即完成，绝不出现「先 putAll 再 expire」的两步写法
        verify(redisTemplate).execute(any(), any(List.class), any(Object[].class));
        verify(redisTemplate, never()).opsForHash();
    }

    /**
     * 脚本返回非 1（脚本未加载/参数非法）时必须降级为 HSET + EXPIRE，而不是静默丢弃写入。
     */
    @Test
    void putHashMapWithTtl_fallsBackWhenScriptRejects() {
        when(redisTemplate.execute(any(), any(List.class), any(Object[].class))).thenReturn(0L);
        HashOperations<String, Object, Object> hashOperations = mock(HashOperations.class);
        when(redisTemplate.opsForHash()).thenReturn(hashOperations);

        redisCache.putHash(RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_RECONCILIATION_DIRTY),
                Map.of("1001", "1"), 600, TimeUnit.SECONDS);

        verify(hashOperations).putAll(any(), any());
        verify(redisTemplate).expire(any(), anyLong(), any(TimeUnit.class));
    }

}