package com.ticketflow.gateway.service;

import com.ticketflow.contract.client.UserClient;
import com.ticketflow.contract.dto.GetChannelDataByCodeDto;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.contract.vo.GetChannelDataVo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 网关渠道配置缓存韧性测试：L1 命中零回源、Redis 过期且下游超时陈旧兜底、启动预热默认渠道。
 */
class GatewayChannelDataServiceResiliencyTest {

    private UserClient userClient;

    private RedisCache redisCache;

    private ThreadPoolExecutor threadPoolExecutor;

    private GatewayChannelDataService channelDataService;

    @BeforeEach
    void setUp() {
        userClient = mock(UserClient.class);
        redisCache = mock(RedisCache.class);
        threadPoolExecutor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>());
        channelDataService = new GatewayChannelDataService(userClient, redisCache, threadPoolExecutor);
    }

    @AfterEach
    void tearDown() {
        threadPoolExecutor.shutdownNow();
    }

    private GetChannelDataVo channel(String code, String secret) {
        GetChannelDataVo vo = new GetChannelDataVo();
        vo.setCode(code);
        vo.setTokenSecret(secret);
        return vo;
    }

    @Test
    void l1HitShouldNotTouchRedisOrFeign() {
        GetChannelDataVo vo = channel("0001", "secret-1");
        when(redisCache.get(any(), eq(GetChannelDataVo.class))).thenReturn(vo);

        GetChannelDataVo first = channelDataService.getChannelDataByCode("0001");
        GetChannelDataVo second = channelDataService.getChannelDataByCode("0001");

        assertEquals("secret-1", first.getTokenSecret());
        assertEquals("secret-1", second.getTokenSecret());
        verify(redisCache, times(1)).get(any(), eq(GetChannelDataVo.class));
        verifyNoInteractions(userClient);
    }

    @Test
    void redisExpiredAndClientTimeoutShouldReturnStaleL1Value() {
        GetChannelDataVo vo = channel("0001", "stale-secret");
        when(redisCache.get(any(), eq(GetChannelDataVo.class))).thenReturn(vo);
        assertEquals("stale-secret", channelDataService.getChannelDataByCode("0001").getTokenSecret());

        // 模拟 L1 过期、Redis 已过期，且下游 user-service 超过等待上限
        // 用 -1 保证 stale 判定稳定为 true（0 在同一毫秒内可能仍判为新鲜，导致用例偶发失败）
        ReflectionTestUtils.setField(channelDataService, "l1FreshMinutes", -1L);
        ReflectionTestUtils.setField(channelDataService, "loadTimeoutMillis", 50L);
        when(redisCache.get(any(), eq(GetChannelDataVo.class))).thenReturn(null);
        when(userClient.getSecretByCode(any(GetChannelDataByCodeDto.class))).thenAnswer(invocation -> {
            Thread.sleep(500L);
            return null;
        });

        GetChannelDataVo fallback = channelDataService.getChannelDataByCode("0001");

        assertEquals("stale-secret", fallback.getTokenSecret());
        verify(userClient).getSecretByCode(any(GetChannelDataByCodeDto.class));
    }

    @Test
    void redisFailureShouldFallbackToL1StaleValue() {
        GetChannelDataVo vo = channel("0001", "stale-secret");
        when(redisCache.get(any(), eq(GetChannelDataVo.class))).thenReturn(vo);
        assertEquals("stale-secret", channelDataService.getChannelDataByCode("0001").getTokenSecret());

        ReflectionTestUtils.setField(channelDataService, "l1FreshMinutes", -1L);
        when(redisCache.get(any(), eq(GetChannelDataVo.class)))
                .thenThrow(new RuntimeException("redis down"));

        GetChannelDataVo fallback = channelDataService.getChannelDataByCode("0001");
        assertEquals("stale-secret", fallback.getTokenSecret());
    }

    @Test
    void startupShouldWarmUpDefaultChannel0001() {
        GetChannelDataVo vo = channel("0001", "warm-secret");
        when(redisCache.get(any(), eq(GetChannelDataVo.class))).thenReturn(null);
        when(userClient.getSecretByCode(any(GetChannelDataByCodeDto.class))).thenReturn(
                com.ticketflow.api.ApiResponse.ok(vo));

        channelDataService.warmUpDefaultChannel();

        org.mockito.ArgumentCaptor<GetChannelDataByCodeDto> captor =
                org.mockito.ArgumentCaptor.forClass(GetChannelDataByCodeDto.class);
        verify(userClient).getSecretByCode(captor.capture());
        assertEquals("0001", captor.getValue().getCode());
        verify(redisCache).set(any(RedisKeyBuild.class), any(GetChannelDataVo.class), eq(60L), eq(TimeUnit.MINUTES));

        // 预热后默认渠道直接命中 L1，不再访问 Redis / Feign
        clearInvocations(redisCache, userClient);
        channelDataService.getChannelDataByCode("0001");
        verifyNoInteractions(redisCache, userClient);
    }
}
