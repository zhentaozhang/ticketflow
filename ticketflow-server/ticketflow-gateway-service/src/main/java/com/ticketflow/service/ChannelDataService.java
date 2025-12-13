package com.ticketflow.service;

import com.ticketflow.client.BaseDataClient;
import com.ticketflow.common.ApiResponse;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.dto.GetChannelDataByCodeDto;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.concurrency.SingleFlight;
import com.ticketflow.util.StringUtil;
import com.ticketflow.vo.GetChannelDataVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 渠道数据获取服务。
 * <p>
 * 作用：
 * Gateway 请求进入时，根据 code 获取对应渠道配置。
 * <p>
 * 数据来源：
 * Redis缓存 -> base-data远程服务 -> Redis缓存。
 * <p>
 * 主要提供：
 * 1. Token签名密钥 tokenSecret
 * <p>
 * Gateway基于Netty Reactor模型，而Feign属于阻塞调用，
 * 所以远程调用放入独立线程池执行，并设置超时保护。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChannelDataService {

    // Feign客户端，用于调用base-data服务获取渠道信息
    // @Lazy避免Feign Bean初始化过程中的循环依赖问题
    @Lazy
    private final BaseDataClient baseDataClient;
    // Redis操作封装，用于缓存渠道配置
    private final RedisCache redisCache;
    // Gateway专用线程池，执行阻塞式Feign调用
    private final ThreadPoolExecutor threadPoolExecutor;
    private final SingleFlight singleFlight = new SingleFlight();

    /**
     * 根据渠道code获取渠道数据。
     * <p>
     * 使用Cache Aside缓存模式：
     * 1. 查询Redis
     * 2. Redis不存在调用base-data
     * 3. 查询成功写入Redis
     */
    public GetChannelDataVo getChannelDataByCode(String code) {
        String effectiveCode = StringUtil.isEmpty(code) ? "0001" : code;

        // 优先查询Redis缓存，减少远程调用
        GetChannelDataVo channelDataVo = getChannelDataByRedis(effectiveCode);
        if (Objects.nonNull(channelDataVo)) {
            return channelDataVo;
        }
        // 缓存不存在，使用 SingleFlight 合并并发回源，避免缓存失效瞬间向 base-data 发起风暴请求
        return singleFlight.execute("CHANNEL_DATA:" + effectiveCode, () -> {
            GetChannelDataVo cached = getChannelDataByRedis(effectiveCode);
            if (Objects.nonNull(cached)) {
                return cached;
            }
            GetChannelDataVo loaded = getChannelDataByClient(effectiveCode);
            setChannelDataRedis(effectiveCode, loaded);
            return loaded;
        });
    }

    /**
     * 从Redis查询渠道配置。
     */
    private GetChannelDataVo getChannelDataByRedis(String code) {
        return redisCache.get(RedisKeyBuild.createRedisKey(RedisKeyManage.CHANNEL_DATA, code), GetChannelDataVo.class);
    }

    /**
     * 将渠道配置写入Redis。
     * <p>
     * 渠道数据变化较少，因此设置较长过期时间。
     */
    private void setChannelDataRedis(String code, GetChannelDataVo getChannelDataVo) {
        redisCache.set(RedisKeyBuild.createRedisKey(RedisKeyManage.CHANNEL_DATA, code), getChannelDataVo,
                60, TimeUnit.MINUTES);
    }

    /**
     * 调用base-data服务查询渠道数据。
     * <p>
     * Feign是同步阻塞调用，
     * Gateway不能直接占用Netty EventLoop线程执行，
     * 所以提交到独立线程池。
     */
    private GetChannelDataVo getChannelDataByClient(String code) {
        GetChannelDataByCodeDto getChannelDataByCodeDto = new GetChannelDataByCodeDto();
        getChannelDataByCodeDto.setCode(code);

        // 在线程池执行Feign调用，避免阻塞Gateway线程
        // 渠道配置含 dataSecretKey/signSecretKey 等私钥，公开接口已不再下发，
        // 这里必须走内部接口（内部令牌由 FeignRequestInterceptor 统一附加）。
        Future<ApiResponse<GetChannelDataVo>> future =
                threadPoolExecutor.submit(() -> baseDataClient.getSecretByCode(getChannelDataByCodeDto));

        try {
            // 最大等待10秒，防止下游服务异常导致Gateway长期阻塞
            ApiResponse<GetChannelDataVo> getChannelDataApiResponse = future.get(10, TimeUnit.SECONDS);

            // 判断远程调用是否成功
            if (Objects.equals(getChannelDataApiResponse.getCode(), BaseCode.SUCCESS.getCode())) {
                return getChannelDataApiResponse.getData();
            }
        } catch (InterruptedException e) {
            // 当前线程被中断：恢复中断标记并取消后台任务
            Thread.currentThread().interrupt();
            future.cancel(true);
            log.error("baseDataClient getSecretByCode Interrupted", e);
            throw new TicketFlowFrameException(BaseCode.THREAD_INTERRUPTED);
        } catch (ExecutionException e) {
            // Feign执行异常，例如网络错误、序列化失败
            log.error("baseDataClient getSecretByCode execution exception", e);
            throw new TicketFlowFrameException(BaseCode.SYSTEM_ERROR);
        } catch (TimeoutException e) {
            // 超时未返回，取消后台任务，避免慢服务拖垮Gateway
            future.cancel(true);
            log.error("baseDataClient getSecretByCode timeout exception", e);
            throw new TicketFlowFrameException(BaseCode.EXECUTE_TIME_OUT);
        }

        // 查询不到渠道数据
        throw new TicketFlowFrameException(BaseCode.CHANNEL_DATA_NOT_EXIST);
    }
}