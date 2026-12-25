package com.ticketflow.program.controller;

import com.ticketflow.api.ApiResponse;
import lombok.RequiredArgsConstructor;
import com.ticketflow.contract.dto.ProgramOrderCreateDto;
import com.ticketflow.enums.ProgramOrderVersion;
import com.ticketflow.program.strategy.ProgramOrderContext;
import com.ticketflow.threadlocal.RequestIdentity;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.program.waitingroom.WaitingRoomService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 下单 API——创建订单/取消订单/获取订单信息
 */
@RestController
@RequestMapping("/program/order")
@Tag(name = "program-order", description = "节目订单")
@RequiredArgsConstructor
public class ProgramOrderController {

    private final ProgramOrderContext programOrderContext;

    @Autowired(required = false)
    private WaitingRoomService waitingRoomService;
    @Operation(summary = "购票V2")
    @PostMapping(value = "/create/v2")
    public ApiResponse<String> createV2(@Valid @RequestBody ProgramOrderCreateDto programOrderCreateDto,
                                        @RequestHeader(value = "X-Admission-Pass", required = false)
                                        String admissionPass) {
        ProgramOrderCreateDto bound = bindLoginUser(programOrderCreateDto);
        consumeAdmissionPass(bound, admissionPass);
        return ApiResponse.ok(programOrderContext.get(ProgramOrderVersion.V2_VERSION.getVersion())
                .createOrder(bound));
    }

    /**
     * 排队室开启时，下单 Lua 前置消费通行证：一证一单，防止 60s 内复用刷票。
     */
    private void consumeAdmissionPass(ProgramOrderCreateDto dto, String admissionPass) {
        if (waitingRoomService == null || !waitingRoomService.isEnabled()) {
            return;
        }
        if (admissionPass == null || admissionPass.isEmpty()
                || !waitingRoomService.consumePass(dto.getProgramId(),
                String.valueOf(dto.getUserId()), admissionPass)) {
            throw new TicketFlowFrameException(BaseCode.WAITING_ROOM_REQUIRED);
        }
    }

    /**
     * 用网关注入的登录身份覆盖请求体里的 userId。
     * <p>
     * 请求体中的 userId 仅为兼容旧客户端而保留，永远不作为权威身份：
     * 否则任何人改一个 userId 就能用别人的账号下单/占用别人的限购额度。
     */
    private ProgramOrderCreateDto bindLoginUser(ProgramOrderCreateDto programOrderCreateDto) {
        programOrderCreateDto.setUserId(RequestIdentity.requireUserId());
        return programOrderCreateDto;
    }
}
