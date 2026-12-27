package com.ticketflow.order.controller;

import com.ticketflow.api.ApiResponse;
import com.ticketflow.order.dto.TicketVerifyDto;
import com.ticketflow.order.service.ticket.TicketService;
import com.ticketflow.threadlocal.RequestIdentity;
import com.ticketflow.order.vo.TicketVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 电子票 API：订单票据查询 / 闸机核销。
 */
@RestController
@RequestMapping("/order/ticket")
@Tag(name = "order-ticket", description = "电子票")
@RequiredArgsConstructor
public class TicketController {

    private final TicketService ticketService;

    /**
     * 查询当前用户订单下的电子票（强制校验订单归属，防止仅凭订单号读取有效入场二维码）。
     */
    @Operation(summary = "查询订单票据")
    @PostMapping("/list")
    public ApiResponse<List<TicketVo>> list(@RequestBody @Valid TicketListRequest request) {
        return ApiResponse.ok(ticketService.listByOrder(request.getOrderNumber(),
                RequestIdentity.requireUserId()));
    }

    /**
     * 闸机核销：验签 → 查票 → 状态 CAS；已核销的重复扫码按幂等成功返回。
     * 核销操作人只认网关注入身份，忽略请求体中的 {@code verifyBy}。
     */
    @Operation(summary = "核销票据")
    @PostMapping("/verify")
    public ApiResponse<TicketVo> verify(@RequestBody @Valid TicketVerifyDto ticketVerifyDto) {
        // 核销人只认网关注入身份，忽略客户端可伪造的 verifyBy 请求字段。
        String authenticatedOperator = String.valueOf(RequestIdentity.requireUserId());
        return ApiResponse.ok(ticketService.verify(ticketVerifyDto, authenticatedOperator));
    }

    /**
     * 查询请求体：单独建类只为一个字段，不如最小内联。
     */
    public static class TicketListRequest {
        @NotNull
        private Long orderNumber;

        public Long getOrderNumber() {
            return orderNumber;
        }

        public void setOrderNumber(Long orderNumber) {
            this.orderNumber = orderNumber;
        }
    }
}
