package com.ticketflow.user.controller;

import com.ticketflow.api.ApiResponse;
import lombok.RequiredArgsConstructor;
import com.ticketflow.contract.dto.TicketUserDto;
import com.ticketflow.contract.dto.TicketUserIdDto;
import com.ticketflow.contract.dto.TicketUserListDto;
import com.ticketflow.user.service.TicketUserService;
import com.ticketflow.contract.vo.TicketUserVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 购票人 API——常用联系人增删改查
 */
@RestController
@RequestMapping("/ticket/user")
@Tag(name = "ticket-user", description = "购票人")
@RequiredArgsConstructor
public class TicketUserController {

    private final TicketUserService ticketUserService;
    @Operation(summary = "查询购票人列表")
    @PostMapping(value = "/list")
    public ApiResponse<List<TicketUserVo>> list(@Valid @RequestBody TicketUserListDto ticketUserListDto) {
        return ApiResponse.ok(ticketUserService.list(ticketUserListDto));
    }

    @Operation(summary = "添加购票人")
    @PostMapping(value = "/add")
    public ApiResponse<Void> add(@Valid @RequestBody TicketUserDto ticketUserDto) {
        ticketUserService.add(ticketUserDto);
        return ApiResponse.ok();
    }

    @Operation(summary = "删除购票人")
    @PostMapping(value = "/delete")
    public ApiResponse<Void> delete(@Valid @RequestBody TicketUserIdDto ticketUserIdDto) {
        ticketUserService.delete(ticketUserIdDto);
        return ApiResponse.ok();
    }
}
