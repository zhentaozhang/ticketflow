package com.ticketflow.order.controller;

import com.ticketflow.api.ApiResponse;
import com.ticketflow.contract.dto.RefundApplyDto;
import com.ticketflow.contract.dto.RefundAuditDto;
import com.ticketflow.order.service.OrderRefundApplyService;
import com.ticketflow.contract.vo.RefundApplyVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 退票申请 API：用户申请 / 用户查询 / 管理端审核。
 * <p>
 * 审核接口由网关管理端令牌过滤器保护（/order/refund/audit），不依赖前端隐藏入口。
 */
@RestController
@RequestMapping("/order/refund")
@Tag(name = "order-refund", description = "退票申请")
@RequiredArgsConstructor
public class OrderRefundController {

    private final OrderRefundApplyService orderRefundApplyService;

    @Operation(summary = "提交退票申请")
    @PostMapping("/apply")
    public ApiResponse<RefundApplyVo> apply(@Valid @RequestBody RefundApplyDto refundApplyDto) {
        return ApiResponse.ok(orderRefundApplyService.apply(refundApplyDto));
    }

    @Operation(summary = "我的退票申请")
    @PostMapping("/list")
    public ApiResponse<List<RefundApplyVo>> list() {
        return ApiResponse.ok(orderRefundApplyService.listMine());
    }

    @Operation(summary = "审核退票申请（管理端）")
    @PostMapping("/audit")
    public ApiResponse<RefundApplyVo> audit(@Valid @RequestBody RefundAuditDto refundAuditDto) {
        return ApiResponse.ok(orderRefundApplyService.audit(refundAuditDto));
    }
}
