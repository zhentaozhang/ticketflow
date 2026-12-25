package com.ticketflow.order.controller;

import com.ticketflow.api.ApiResponse;
import com.ticketflow.order.dto.WaitlistCancelDto;
import com.ticketflow.order.dto.WaitlistCreateDto;
import com.ticketflow.order.entity.WaitlistOrder;
import com.ticketflow.order.service.waitlist.WaitlistOrderService;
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
public class WaitlistOrderController {

    private final WaitlistOrderService waitlistOrderService;

    @PostMapping("/create")
    public ApiResponse<Long> create(@RequestBody WaitlistCreateDto dto) {
        return ApiResponse.ok(waitlistOrderService.create(RequestIdentity.requireUserId(), dto));
    }

    @PostMapping("/cancel")
    public ApiResponse<Boolean> cancel(@RequestBody WaitlistCancelDto dto) {
        return ApiResponse.ok(waitlistOrderService.cancel(RequestIdentity.requireUserId(), dto));
    }

    @PostMapping("/list")
    public ApiResponse<List<WaitlistOrder>> list() {
        return ApiResponse.ok(waitlistOrderService.list(RequestIdentity.requireUserId()));
    }
}
