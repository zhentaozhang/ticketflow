package com.ticketflow.order.controller;

import com.ticketflow.api.ApiResponse;
import com.ticketflow.order.dto.RefundApplyDto;
import com.ticketflow.order.dto.RefundAuditDto;
import com.ticketflow.order.service.refund.RefundApplyService;
import com.ticketflow.order.vo.RefundApplyVo;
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
public class RefundApplyController {

    private final RefundApplyService refundApplyService;

    /**
     * 提交退票申请：仅已支付订单可申请，当前只支持整单退，退款金额取订单实付金额。
     */
    @Operation(summary = "提交退票申请")
    @PostMapping("/apply")
    public ApiResponse<RefundApplyVo> apply(@Valid @RequestBody RefundApplyDto refundApplyDto) {
        return ApiResponse.ok(refundApplyService.apply(refundApplyDto));
    }

    /**
     * 当前登录用户的退票申请列表（最近 50 条）。
     */
    @Operation(summary = "我的退票申请")
    @PostMapping("/list")
    public ApiResponse<List<RefundApplyVo>> list() {
        return ApiResponse.ok(refundApplyService.listMine());
    }

    /**
     * 审核退票申请（管理端，网关 {@code X-Admin-Token} 保护）：通过后订单进入退款中并调用渠道退款，
     * 拒绝只更新申请单状态。
     */
    @Operation(summary = "审核退票申请（管理端）")
    @PostMapping("/audit")
    public ApiResponse<RefundApplyVo> audit(@Valid @RequestBody RefundAuditDto refundAuditDto) {
        return ApiResponse.ok(refundApplyService.audit(refundAuditDto));
    }
}
