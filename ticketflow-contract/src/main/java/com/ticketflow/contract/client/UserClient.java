package com.ticketflow.contract.client;

import com.ticketflow.api.ApiResponse;
import com.ticketflow.contract.dto.GetChannelDataByCodeDto;
import com.ticketflow.contract.dto.TicketUserListDto;
import com.ticketflow.contract.dto.UserGetAndTicketUserListDto;
import com.ticketflow.contract.vo.GetChannelDataVo;
import com.ticketflow.contract.vo.TicketUserVo;
import com.ticketflow.contract.vo.UserGetAndTicketUserListVo;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;

import java.util.List;

import static com.ticketflow.constant.Constant.SPRING_INJECT_PREFIX_DISTINCTION_NAME;

/**
 * 用户服务 Feign 客户端（声明式 HTTP 调用）。
 * 下游服务通过此接口查询用户基础信息和购票人列表
 */
@FeignClient(value = SPRING_INJECT_PREFIX_DISTINCTION_NAME + "-" + "user-service",
        contextId = "userClient")
//                ↑ Nacos 注册名 = ticketflow-user-service  ↑ order-service 下单时查购票人用
//                显式 contextId（固定字符串）→ feign.client.config.userClient.* 超时配置与前缀解耦
public interface UserClient {

    /**
     * 查询购票人列表(通过userId)
     * 下单时选择已有购票人
     */
    @PostMapping(value = "/ticket/user/list")
    ApiResponse<List<TicketUserVo>> list(TicketUserListDto dto);

    /**
     * 合并查询：用户信息 + 购票人列表（一次RPC查完）
     */
    @PostMapping(value = "/user/get/user/ticket/list")
    ApiResponse<UserGetAndTicketUserListVo> getUserAndTicketUserList(UserGetAndTicketUserListDto dto);

    /**
     * 根据code查询渠道私密配置（含 RSA/AES 私钥、tokenSecret），仅内部令牌保护的服务间调用。
     */
    @PostMapping(value = "/channel/data/getSecretByCode")
    ApiResponse<GetChannelDataVo> getSecretByCode(GetChannelDataByCodeDto dto);

}
