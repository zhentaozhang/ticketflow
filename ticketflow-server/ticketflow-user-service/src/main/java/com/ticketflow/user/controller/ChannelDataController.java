package com.ticketflow.user.controller;

import com.ticketflow.api.ApiResponse;
import com.ticketflow.contract.dto.GetChannelDataByCodeDto;
import com.ticketflow.user.service.UserChannelDataService;
import com.ticketflow.contract.vo.GetChannelDataVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 渠道 API——内部渠道配置查询。
 * <p>
 * 只保留内部接口 {@code /getSecretByCode}，返回含 RSA/AES 私钥与 tokenSecret 的完整配置；
 * 由 InternalTokenFilter 校验服务间内部令牌，外部请求在网关层已被封禁。
 */
@RestController
@RequestMapping("/channel/data")
@Tag(name = "channel-data", description = "渠道数据")
@RequiredArgsConstructor
public class ChannelDataController {

    private final UserChannelDataService channelDataService;

    /**
     * 内部接口（服务间调用）：按渠道 code 查询含 RSA/AES 私钥与 tokenSecret 的完整配置；
     * 网关已封禁外部访问，下游由 InternalTokenFilter 校验内部令牌。
     */
    @Operation(summary = "通过code查询渠道私密配置（仅内部调用）")
    @PostMapping(value = "/getSecretByCode")
    public ApiResponse<GetChannelDataVo> getSecretByCode(@Valid @RequestBody GetChannelDataByCodeDto getChannelDataByCodeDto) {
        return ApiResponse.ok(channelDataService.getSecretByCode(getChannelDataByCodeDto));
    }
}
