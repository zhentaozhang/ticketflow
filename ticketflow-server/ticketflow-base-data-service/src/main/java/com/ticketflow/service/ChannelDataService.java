package com.ticketflow.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.dto.GetChannelDataByCodeDto;
import com.ticketflow.entity.ChannelTableData;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.service.enums.Status;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.mapper.ChannelDataMapper;
import com.ticketflow.vo.GetChannelDataVo;
import cn.hutool.core.bean.BeanUtil;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import java.util.Objects;

/**
 * 渠道数据服务——管理客户端渠道（App/Web/小程序等）的注册与查询。
 * <p>
 * 密钥治理约定（修复 P0-5）：
 * 只保留内部查询 {@link #getSecretByCode}，返回含私钥的 {@link GetChannelDataVo}；
 * 该接口只允许服务间调用，由 InternalTokenFilter 与服务端内部令牌保护。
 * status 同时是 MyBatis-Plus 的逻辑删除标记（0=删除/禁用，1=正常），因此未启用的渠道
 * 对所有查询链路天然不可见——即使有人在库里插了脏数据，也拿不到一个可用的信任锚。
 */
@Service
@RequiredArgsConstructor
public class ChannelDataService {

    /** 本地缓存条目上限：渠道 code 是个位数量级，64 足够且绝不会无界增长。 */
    private static final int LOCAL_CACHE_SIZE = 64;

    /** 本地缓存有效期（毫秒）：比网关侧 60 分钟短得多，密钥轮换能较快生效。 */
    private static final long LOCAL_CACHE_TTL_MILLIS = 5 * 60 * 1000L;

    /**
     * 渠道配置的本地缓存（带时间戳的极简实现，不引入新依赖）。
     * <p>
     * 渠道数据是"读极多、写极少"的配置：网关缓存 60 分钟后到期的那一瞬间，
     * 所有副本会同时回源，直接压到 d_channel_data。这里加一层 5 分钟的本地缓存把峰值摊平。
     * 失效入口见 {@link #evict(String)}。
     */
    private final Map<String, CachedChannel> localCache = new ConcurrentHashMap<>(LOCAL_CACHE_SIZE);

    private final ChannelDataMapper channelDataMapper;
    /**
     * 内部查询：返回含 RSA/AES 私钥与 tokenSecret 的完整渠道配置。
     * 只允许服务端进程调用（内部令牌保护）。
     */
    public GetChannelDataVo getSecretByCode(GetChannelDataByCodeDto dto) {
        String code = dto.getCode();
        CachedChannel cached = code == null ? null : localCache.get(code);
        if (Objects.nonNull(cached) && !cached.expired()) {
            // 返回副本：调用方可能改动字段（如脱敏），共享同一实例会把改动带进缓存
            GetChannelDataVo copy = new GetChannelDataVo();
            BeanUtil.copyProperties(cached.value(), copy);
            return copy;
        }
        ChannelTableData channelData = selectRunningChannel(code);
        if (Objects.isNull(channelData)) {
            throw new TicketFlowFrameException(BaseCode.CHANNEL_DATA_NOT_EXIST);
        }
        GetChannelDataVo getChannelDataVo = new GetChannelDataVo();
        BeanUtil.copyProperties(channelData, getChannelDataVo);
        if (code != null) {
            if (localCache.size() >= LOCAL_CACHE_SIZE) {
                // 基数虽小，也不放任无界：满了只清过期项，仍然满了就跳过缓存（DB 才是权威）
                localCache.entrySet().removeIf(entry -> entry.getValue().expired());
            }
            if (localCache.size() < LOCAL_CACHE_SIZE) {
                localCache.put(code, new CachedChannel(getChannelDataVo, System.currentTimeMillis()));
            }
        }
        return getChannelDataVo;
    }

    /**
     * 失效指定渠道的本地缓存（密钥轮换/渠道停用时由运维入口调用）。
     */
    public void evict(String code) {
        if (code != null) {
            localCache.remove(code);
        }
    }

    /** 带写入时间戳的缓存条目。 */
    private record CachedChannel(GetChannelDataVo value, long writtenAtMillis) {

        boolean expired() {
            return System.currentTimeMillis() - writtenAtMillis > LOCAL_CACHE_TTL_MILLIS;
        }
    }

    /**
     * 查询"启用状态"的渠道。status 既是业务状态也是逻辑删除标记，
     * 所以未审核（0）的渠道在这里查不到。
     */
    private ChannelTableData selectRunningChannel(String code) {
        LambdaQueryWrapper<ChannelTableData> wrapper = Wrappers.lambdaQuery(ChannelTableData.class)
                .eq(ChannelTableData::getStatus, Status.RUN.getCode())
                .eq(ChannelTableData::getCode, code);
        return channelDataMapper.selectOne(wrapper);
    }
}