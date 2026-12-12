package com.ticketflow.controller;

import com.ticketflow.common.ApiResponse;
import lombok.RequiredArgsConstructor;
import com.ticketflow.dto.GetChannelDataByCodeDto;
import com.ticketflow.service.ChannelDataService;
import com.ticketflow.vo.GetChannelDataVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 渠道 API——客户端渠道注册与查询
 * <p>
 * 密钥治理（P0-5）：
 * 只保留内部接口 {@code /getSecretByCode}，返回含 RSA/AES 私钥与 tokenSecret 的完整配置；
 * 由 InternalTokenFilter 校验服务间内部令牌，外部请求在网关层已被封禁。
 */
@RestController
@RequestMapping("/channel/data")
@Tag(name = "channel-data", description = "渠道数据")
@RequiredArgsConstructor
public class ChannelDataController {

    private final ChannelDataService channelDataService;
    /**
     * 内部查询：网关验签/解密、user-service 生成 token 需要私密配置，只能服务端调用。
     */
    @Operation(summary = "通过code查询渠道私密配置（仅内部调用）")
    @PostMapping(value = "/getSecretByCode")
    public ApiResponse<GetChannelDataVo> getSecretByCode(@Valid @RequestBody GetChannelDataByCodeDto getChannelDataByCodeDto) {
        GetChannelDataVo getChannelDataVo = channelDataService.getSecretByCode(getChannelDataByCodeDto);
        return ApiResponse.ok(getChannelDataVo);
    }

    /**
     * 失效指定渠道的本地缓存（密钥轮换 / 渠道停用后由运维调用）。
     * <p>
     * <b>为什么必须有这个入口</b>：本服务的渠道数据有 5 分钟本地缓存。
     * 没有失效入口时，密钥轮换要等 TTL 自然到期——期间用旧密钥签的请求全部失败，
     * 而运维手上唯一的应对手段是"重启服务"。
     * <p>
     * 只清本地缓存，不动 Redis 与数据库：那时长数据由各自的 TTL / 写入方负责。
     * 路径落在 {@code /channel/**} 下，已由网关的 InternalAccessFilter 拦成仅服务间可调用。
     */
    @Operation(summary = "失效渠道本地缓存（仅内部调用）")
    @PostMapping(value = "/evict")
    public ApiResponse<Boolean> evict(@Valid @RequestBody GetChannelDataByCodeDto getChannelDataByCodeDto) {
        channelDataService.evict(getChannelDataByCodeDto.getCode());
        return ApiResponse.ok(Boolean.TRUE);
    }
}
