package com.ticketflow.order.controller;

import com.ticketflow.api.ApiResponse;
import lombok.RequiredArgsConstructor;
import com.ticketflow.contract.dto.AccountOrderCountDto;
import com.ticketflow.order.dto.OrderCancelDto;
import com.ticketflow.order.dto.OrderGetDto;
import com.ticketflow.order.dto.OrderListDto;
import com.ticketflow.order.dto.OrderPayCheckDto;
import com.ticketflow.order.dto.OrderPayDto;
import com.ticketflow.order.service.order.OrderService;
import com.ticketflow.contract.vo.AccountOrderCountVo;
import com.ticketflow.order.vo.OrderGetVo;
import com.ticketflow.order.vo.OrderListVo;
import com.ticketflow.order.vo.OrderPayCheckVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 订单 API——订单列表/详情/创建/取消
 */
@RestController
@RequestMapping("/order")
@Tag(name = "order", description = "订单")
@RequiredArgsConstructor
public class OrderController {
    
    private final OrderService orderService;
    
    
    /**
     * 发起支付：锁内校验订单并记录渠道类型，锁外调用渠道；返回渠道支付表单/链接。
     * 订单归属校验在支付服务内完成。
     */
    @Operation(summary  = "订单支付")
    @PostMapping(value = "/pay")
    public ApiResponse<String> pay(@Valid @RequestBody OrderPayDto orderPayDto) {
        return ApiResponse.ok(orderService.pay(orderPayDto));
    }
    
    /**
     * 查询支付结果并收敛订单状态：无锁读订单 → 锁外查渠道 → 锁内重读、状态机校验与条件更新。
     */
    @Operation(summary  = "订单支付后状态检查")
    @PostMapping(value = "/pay/check")
    public ApiResponse<OrderPayCheckVo> payCheck(@Valid @RequestBody OrderPayCheckDto orderPayCheckDto) {
        return ApiResponse.ok(orderService.payCheck(orderPayCheckDto));
    }
    
    /**
     * 支付宝异步通知入口：验签 → 锁订单 → 本地状态迁移（已取消订单自动转退款）；
     * 返回给支付宝的应答字符串。
     */
    @Operation(summary  = "支付宝支付后回调通知")
    @PostMapping(value = "/alipay/notify")
    public String alipayNotify(HttpServletRequest request) {
        return orderService.alipayNotify(request);
    }

    /**
     * 当前用户的订单分页列表：按创建时间倒序，默认每页 20、上限 50，附购票人数量。
     */
    @Operation(summary  = "查看订单列表")
    @PostMapping(value = "/select/list")
    public ApiResponse<List<OrderListVo>> selectList(@Valid @RequestBody OrderListDto orderListDto) {
        return ApiResponse.ok(orderService.selectList(orderListDto));
    }
    
    /**
     * 订单详情：校验归属后聚合订单主表、购票人明细与用户/观演人信息。
     */
    @Operation(summary  = "查看订单详情")
    @PostMapping(value = "/get")
    public ApiResponse<OrderGetVo> get(@Valid @RequestBody OrderGetDto orderGetDto) {
        return ApiResponse.ok(orderService.get(orderGetDto));
    }
    
    /**
     * 内部接口（仅 program-service 调用）：当前用户在指定节目下的订单数量，用于限购判断。
     */
    @Operation(summary  = "账户下某个节目的订单数量(不提供给前端调用，只允许内部program服务调用)")
    @PostMapping(value = "/account/order/count")
    public ApiResponse<AccountOrderCountVo> accountOrderCount(@Valid @RequestBody AccountOrderCountDto accountOrderCountDto) {
        return ApiResponse.ok(orderService.accountOrderCount(accountOrderCountDto));
    }
    
    /**
     * 内部接口（仅 program-service 孤儿锁座回收调用）：按 userId + orderNumber 点查订单是否存在。
     */
    @Operation(summary = "订单是否存在(不提供给前端调用，只允许内部program服务调用)")
    @PostMapping(value = "/interior/order/exists")
    public ApiResponse<Boolean> exists(@Valid @RequestBody com.ticketflow.contract.dto.OrderExistsDto orderExistsDto) {
        return ApiResponse.ok(orderService.exists(orderExistsDto));
    }

    /**
     * 建单完成轮询标记（{@code ORDER_MQ}，保留 10 分钟）：返回订单号；未建单或标记过期返回 null。
     */
    @Operation(summary  = "查看缓存中的订单")
    @PostMapping(value = "/get/cache")
    public ApiResponse<String> getCache(@Valid @RequestBody OrderGetDto orderGetDto) {
        return ApiResponse.ok(orderService.getCache(orderGetDto));
    }
    
    /**
     * 取消未支付订单：校验归属当前用户且状态为未支付，执行取消并释放座位/余票（幂等入口）。
     */
    @Operation(summary  = "订单详情取消")
    @PostMapping(value = "/cancel")
    public ApiResponse<Boolean> cancel(@Valid @RequestBody OrderCancelDto orderCancelDto) {
        return ApiResponse.ok(orderService.initiateCancel(orderCancelDto));
    }
    
}