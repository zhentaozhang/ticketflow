package com.ticketflow.contract.client;

import com.ticketflow.api.ApiResponse;
import com.ticketflow.contract.dto.AccountOrderCountDto;
import com.ticketflow.contract.dto.OrderExistsDto;
import com.ticketflow.contract.vo.AccountOrderCountVo;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;

import static com.ticketflow.constant.Constant.SPRING_INJECT_PREFIX_DISTINCTION_NAME;

/**
 * 订单服务 Feign 客户端。
 * program-service 和 gateway 通过此接口查询账户下单数量
 */
@FeignClient(value = SPRING_INJECT_PREFIX_DISTINCTION_NAME+"-"+"order-service",
        contextId = "orderClient")
//                ↑ Nacos 服务名  ↑ program-service 下单时调用
//                显式 contextId（固定字符串）→ feign.client.config.orderClient.* 超时配置与前缀解耦
public interface OrderClient {
    
    /** 限购检查：账户下某个节目的已购订单数量 */
    @PostMapping("/order/account/order/count")
    ApiResponse<AccountOrderCountVo> accountOrderCount(AccountOrderCountDto dto);

    /**
     * 订单存在性查询（内部接口）。
     * <p>
     * 孤儿锁座回收用它判断「Lua 已扣减、但可能没建成订单」的那笔单到底存不存在。
     * 两个条件都是分片键，因此是单分片点查，不会广播。
     */
    @PostMapping("/order/interior/order/exists")
    ApiResponse<Boolean> exists(OrderExistsDto dto);
}