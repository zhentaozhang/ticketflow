package com.ticketflow.user.service;

import cn.hutool.core.bean.BeanUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.contract.dto.GetChannelDataByCodeDto;
import com.ticketflow.user.entity.ChannelTableData;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.user.mapper.ChannelDataMapper;
import com.ticketflow.user.enums.Status;
import com.ticketflow.contract.vo.GetChannelDataVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 渠道数据服务——管理客户端渠道（App/Web/小程序等）的注册与查询。
 * <p>
 * 只保留内部查询 {@link #getSecretByCode}，返回含私钥的 {@link GetChannelDataVo}；
 * 接口由 InternalTokenFilter 与服务端内部令牌保护。
 */
@Service
@RequiredArgsConstructor
public class UserChannelDataService {

    /** 本地缓存条目上限：渠道 code 是个位数量级，64 足够且绝不会无界增长。 */
    private static final int LOCAL_CACHE_SIZE = 64;

    /** 本地缓存有效期（毫秒）：比网关侧 60 分钟短得多，密钥轮换能较快生效。 */
    private static final long LOCAL_CACHE_TTL_MILLIS = 5 * 60 * 1000L;

    private final Map<String, CachedChannel> localCache = new ConcurrentHashMap<>(LOCAL_CACHE_SIZE);

    private final ChannelDataMapper channelDataMapper;

    /**
     * 内部查询：返回含 RSA/AES 私钥与 tokenSecret 的完整渠道配置。
     * 只允许服务端进程调用（内部令牌保护）。
     * @throws TicketFlowFrameException 渠道不存在或未启用（{@code CHANNEL_DATA_NOT_EXIST}）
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
