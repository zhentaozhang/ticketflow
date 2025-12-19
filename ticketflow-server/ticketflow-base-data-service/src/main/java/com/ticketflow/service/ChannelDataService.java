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

    private final ChannelDataMapper channelDataMapper;
    /**
     * 内部查询：返回含 RSA/AES 私钥与 tokenSecret 的完整渠道配置。
     * 只允许服务端进程调用（内部令牌保护）。
     */
    public GetChannelDataVo getSecretByCode(GetChannelDataByCodeDto dto) {
        ChannelTableData channelData = selectRunningChannel(dto.getCode());
        if (Objects.isNull(channelData)) {
            throw new TicketFlowFrameException(BaseCode.CHANNEL_DATA_NOT_EXIST);
        }
        GetChannelDataVo getChannelDataVo = new GetChannelDataVo();
        BeanUtil.copyProperties(channelData, getChannelDataVo);
        return getChannelDataVo;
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
