package com.ticketflow.gateway.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.ticketflow.contract.client.UserClient;
import com.ticketflow.api.ApiResponse;
import com.ticketflow.concurrency.SingleFlight;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.contract.dto.GetChannelDataByCodeDto;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.util.StringUtil;
import com.ticketflow.contract.vo.GetChannelDataVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 渠道数据获取服务。
 * <p>
 * 三级读取：L1 Caffeine → Redis → user-service。L1 命中时零 Redis / 零 Feign；
 * Redis 过期且下游超时时，返回 L1 最近一次有效值兜底，避免渠道配置失效瞬间把网关拖进串行阻塞。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GatewayChannelDataService {

    private static final String DEFAULT_CHANNEL_CODE = "0001";
    private static final long REDIS_TTL_MINUTES = 60L;
    private static final long LOCAL_CACHE_MAX_SIZE = 64L;
    private static final long LOCAL_CACHE_RETAIN_HOURS = 24L;

    private final UserClient userClient;
    private final RedisCache redisCache;
    private final ThreadPoolExecutor threadPoolExecutor;
    private final SingleFlight singleFlight = new SingleFlight();

    /** L1 新鲜期；超过后回 Redis 校验，但条目仍保留用于陈旧兜底。 */
    @Value("${ticketflow.gateway.channel-l1-fresh-minutes:60}")
    private long l1FreshMinutes = 60L;

    /** 等待下游 user-service 的绝对上限（毫秒）。 */
    @Value("${ticketflow.gateway.channel-load-timeout-ms:10000}")
    private long loadTimeoutMillis = 10_000L;

    private final Cache<String, CachedChannel> localCache = Caffeine.newBuilder()
            .maximumSize(LOCAL_CACHE_MAX_SIZE)
            .expireAfterWrite(LOCAL_CACHE_RETAIN_HOURS, TimeUnit.HOURS)
            .build();

    /**
     * 根据渠道 code 获取渠道数据，空 code 回退默认渠道 0001。
     */
    public GetChannelDataVo getChannelDataByCode(String code) {
        String effectiveCode = StringUtil.isEmpty(code) ? DEFAULT_CHANNEL_CODE : code;

        CachedChannel cached = localCache.getIfPresent(effectiveCode);
        if (Objects.nonNull(cached) && !cached.stale(l1FreshMinutes)) {
            return copy(cached.value());
        }

        GetChannelDataVo redisValue = getChannelDataByRedis(effectiveCode);
        if (Objects.nonNull(redisValue)) {
            putLocalCache(effectiveCode, redisValue);
            return copy(redisValue);
        }

        try {
            // SingleFlight 合并并发回源，避免 Redis 失效瞬间向 user-service 发起风暴请求
            return singleFlight.execute("CHANNEL_DATA:" + effectiveCode, () -> {
                CachedChannel fresh = localCache.getIfPresent(effectiveCode);
                if (Objects.nonNull(fresh) && !fresh.stale(l1FreshMinutes)) {
                    return copy(fresh.value());
                }
                GetChannelDataVo rechecked = getChannelDataByRedis(effectiveCode);
                if (Objects.nonNull(rechecked)) {
                    putLocalCache(effectiveCode, rechecked);
                    return copy(rechecked);
                }
                GetChannelDataVo loaded = getChannelDataByClient(effectiveCode);
                setChannelDataRedis(effectiveCode, loaded);
                putLocalCache(effectiveCode, loaded);
                return copy(loaded);
            });
        } catch (RuntimeException e) {
            if (Objects.nonNull(cached)) {
                log.warn("加载渠道配置失败，返回 L1 陈旧值兜底 code : {}", effectiveCode, e);
                return copy(cached.value());
            }
            throw e;
        }
    }

    /**
     * 启动完成后预热默认渠道 0001，避免首批请求触发同步回源。
     * 预热失败不阻塞启动，由后续请求或重试继续加载。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void warmUpDefaultChannel() {
        try {
            getChannelDataByCode(DEFAULT_CHANNEL_CODE);
        } catch (Exception e) {
            log.warn("预热默认渠道 {} 失败", DEFAULT_CHANNEL_CODE, e);
        }
    }

    private GetChannelDataVo getChannelDataByRedis(String code) {
        try {
            return redisCache.get(RedisKeyBuild.createRedisKey(RedisKeyManage.CHANNEL_DATA, code),
                    GetChannelDataVo.class);
        } catch (Exception e) {
            // Redis 异常不阻断：降级走回源/陈旧 L1 兜底，避免渠道配置读取把网关拖成 500
            log.warn("读取渠道配置 Redis 失败，降级处理 code : {}", code, e);
            return null;
        }
    }

    private void setChannelDataRedis(String code, GetChannelDataVo getChannelDataVo) {
        redisCache.set(RedisKeyBuild.createRedisKey(RedisKeyManage.CHANNEL_DATA, code), getChannelDataVo,
                REDIS_TTL_MINUTES, TimeUnit.MINUTES);
    }

    private void putLocalCache(String code, GetChannelDataVo value) {
        GetChannelDataVo snapshot = copy(value);
        localCache.put(code, new CachedChannel(snapshot, System.currentTimeMillis()));
    }

    private GetChannelDataVo copy(GetChannelDataVo source) {
        GetChannelDataVo target = new GetChannelDataVo();
        target.setId(source.getId());
        target.setName(source.getName());
        target.setCode(source.getCode());
        target.setIntroduce(source.getIntroduce());
        target.setStatus(source.getStatus());
        target.setSignPublicKey(source.getSignPublicKey());
        target.setSignSecretKey(source.getSignSecretKey());
        target.setAesKey(source.getAesKey());
        target.setDataPublicKey(source.getDataPublicKey());
        target.setDataSecretKey(source.getDataSecretKey());
        target.setTokenSecret(source.getTokenSecret());
        return target;
    }

    /**
     * 调用 user-service 查询渠道私密配置。
     * Feign 是同步阻塞调用，提交到独立线程池并设置超时，避免占用 Netty EventLoop。
     */
    private GetChannelDataVo getChannelDataByClient(String code) {
        GetChannelDataByCodeDto dto = new GetChannelDataByCodeDto();
        dto.setCode(code);

        AtomicReference<ApiResponse<GetChannelDataVo>> responseRef = new AtomicReference<>();
        Future<?> future = threadPoolExecutor.submit(() -> responseRef.set(userClient.getSecretByCode(dto)));

        try {
            future.get(loadTimeoutMillis, TimeUnit.MILLISECONDS);
            ApiResponse<GetChannelDataVo> response = responseRef.get();
            if (Objects.nonNull(response)
                    && Objects.equals(response.getCode(), BaseCode.SUCCESS.getCode())
                    && Objects.nonNull(response.getData())) {
                return response.getData();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            log.error("userClient getSecretByCode Interrupted", e);
            throw new TicketFlowFrameException(BaseCode.THREAD_INTERRUPTED);
        } catch (ExecutionException e) {
            log.error("userClient getSecretByCode execution exception", e);
            throw new TicketFlowFrameException(BaseCode.SYSTEM_ERROR);
        } catch (TimeoutException e) {
            future.cancel(true);
            log.error("userClient getSecretByCode timeout exception", e);
            throw new TicketFlowFrameException(BaseCode.EXECUTE_TIME_OUT);
        }
        throw new TicketFlowFrameException(BaseCode.CHANNEL_DATA_NOT_EXIST);
    }

    private record CachedChannel(GetChannelDataVo value, long writtenAtMillis) {

        boolean stale(long freshMinutes) {
            return System.currentTimeMillis() - writtenAtMillis > TimeUnit.MINUTES.toMillis(freshMinutes);
        }
    }
}
