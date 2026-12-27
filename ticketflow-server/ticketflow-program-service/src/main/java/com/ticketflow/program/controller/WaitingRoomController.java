package com.ticketflow.program.controller;

import com.ticketflow.api.ApiResponse;
import com.ticketflow.program.dto.WaitingRoomRequest;
import com.ticketflow.threadlocal.RequestIdentity;
import com.ticketflow.program.vo.WaitingRoomVo;
import com.ticketflow.program.waitingroom.WaitingRoomService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 虚拟排队室 API。
 */
@RestController
@RequestMapping("/program/waiting-room")
@Tag(name = "waiting-room", description = "虚拟排队室")
@RequiredArgsConstructor
public class WaitingRoomController {

    private final WaitingRoomService waitingRoomService;

    /**
     * 进入排队室：低负载/关闭排队室时直通并签发通行证，否则取号排队；用户取网关注入身份。
     */
    @Operation(summary = "进入排队室取号")
    @PostMapping("/enter")
    public ApiResponse<WaitingRoomVo> enter(@Valid @RequestBody WaitingRoomRequest request) {
        return ApiResponse.ok(waitingRoomService.enter(request.getProgramId(), String.valueOf(RequestIdentity.requireUserId())));
    }

    /**
     * 轮询排队进度：返回当前水位与是否放行，已放行时补签准入通行证。
     */
    @Operation(summary = "轮询排队进度并领取通行证")
    @GetMapping("/poll")
    public ApiResponse<WaitingRoomVo> poll(@RequestParam("programId") Long programId) {
        return ApiResponse.ok(waitingRoomService.poll(programId, String.valueOf(RequestIdentity.requireUserId())));
    }
}
