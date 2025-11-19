package com.ticketflow.client;

import com.ticketflow.common.ApiResponse;
import com.ticketflow.dto.AreaGetDto;
import com.ticketflow.dto.AreaSelectDto;
import com.ticketflow.dto.GetChannelDataByCodeDto;
import com.ticketflow.vo.AreaVo;
import com.ticketflow.vo.GetChannelDataVo;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;

import java.util.List;

import static com.ticketflow.constant.Constant.SPRING_INJECT_PREFIX_DISTINCTION_NAME;

/**
 * 基础数据服务 Feign 客户端。
 * gateway 通过此接口查询渠道配置、Token TTL、地区数据
 */
@FeignClient(value = SPRING_INJECT_PREFIX_DISTINCTION_NAME + "-" + "base-data-service",
        contextId = "baseDataClient")
//                ↑ 服务名 = ticketflow-base-data-service  ↑ 被 gateway 和 program-service 使用
//                显式 contextId（固定字符串）→ feign.client.config.baseDataClient.* 超时配置与前缀解耦
public interface BaseDataClient {
    /**
     * 根据code查询渠道私密配置（含 RSA/AES 私钥、tokenSecret）。
     * <p>
     * 仅供服务端进程调用：需要携带内部令牌头（由 FeignRequestInterceptor 自动附加）。
     */
    @PostMapping("/channel/data/getSecretByCode")
    ApiResponse<GetChannelDataVo> getSecretByCode(GetChannelDataByCodeDto dto);

    /**
     * 根据id集合批量查询地区名
     * program-service 查节目列表时用来填充 areaName
     */
    @PostMapping(value = "/area/selectByIdList")
    ApiResponse<List<AreaVo>> selectByIdList(AreaSelectDto dto);

    /**
     * 根据id查单个地区
     */
    @PostMapping(value = "/area/getById")
    ApiResponse<AreaVo> getById(AreaGetDto dto);
}
