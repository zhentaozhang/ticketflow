package com.ticketflow.order.controller;

import com.ticketflow.api.ApiResponse;
import com.ticketflow.order.dto.WaitlistCancelDto;
import com.ticketflow.order.dto.WaitlistCreateDto;
import com.ticketflow.order.entity.WaitlistOrder;
import com.ticketflow.order.service.waitlist.WaitlistService;
import com.ticketflow.threadlocal.RequestIdentity;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 候补订单 API。
 */
@RestController
@RequestMapping("/order/waitlist")
@RequiredArgsConstructor
public class WaitlistController {

    private final WaitlistService waitlistService;

    /**
     * 创建候补订单：用户身份以网关注入为准；校验票数上限、金额与票档价一致、观演人数匹配，
     * 写入候补表（状态 1 待兑现）并入 Redis 候补队列。
     *
     * @param dto 候补参数
     * @return 候补号 waitlistNo
     */
    @PostMapping("/create")
    public ApiResponse<Long> create(@RequestBody WaitlistCreateDto dto) {
        return ApiResponse.ok(waitlistService.create(RequestIdentity.requireUserId(), dto));
    }

    /**
     * 取消候补：仅待兑现状态可取消，成功后从候补队列出队；状态已变更返回 false。
     */
    @PostMapping("/cancel")
    public ApiResponse<Boolean> cancel(@RequestBody WaitlistCancelDto dto) {
        return ApiResponse.ok(waitlistService.cancel(RequestIdentity.requireUserId(), dto));
    }

    /**
     * 当前登录用户的候补列表（按创建时间倒序）。
     */
    @PostMapping("/list")
    public ApiResponse<List<WaitlistOrder>> list() {
        return ApiResponse.ok(waitlistService.list(RequestIdentity.requireUserId()));
    }
}
