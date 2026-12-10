package com.ticketflow.service;

import cn.hutool.core.bean.BeanUtil;
import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.client.PayClient;
import com.ticketflow.common.ApiResponse;
import com.ticketflow.conf.OrderProperties;
import com.ticketflow.dto.NotifyDto;
import com.ticketflow.dto.OrderPayCheckDto;
import com.ticketflow.dto.OrderPayDto;
import com.ticketflow.dto.PayDto;
import com.ticketflow.dto.TradeCheckDto;
import com.ticketflow.entity.Order;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.PayBillStatus;
import com.ticketflow.enums.PayChannel;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.mapper.OrderMapper;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.redisson.servicelock.LockType;
import com.ticketflow.redisson.servicelock.annotion.ServiceLock;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.request.CustomizeRequestWrapper;
import com.ticketflow.util.DateUtils;
import com.ticketflow.util.StringUtil;
import com.ticketflow.vo.NotifyVo;
import com.ticketflow.vo.OrderPayCheckVo;
import com.ticketflow.vo.TradeCheckVo;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static com.ticketflow.constant.Constant.ALIPAY_NOTIFY_FAILURE_RESULT;
import static com.ticketflow.constant.Constant.ALIPAY_NOTIFY_SUCCESS_RESULT;
import static com.ticketflow.core.DistributedLockConstants.UPDATE_ORDER_STATUS_LOCK;

/**
 * 支付发起、支付结果核对与支付宝回调编排。
 * <p>
 * 订单归属、渠道验签、本地状态 CAS、并发仲裁和退款收尾保持原有顺序；
 * 真正的状态迁移统一委托 {@link OrderLifecycleService}，由其保证事务和 afterCommit 边界。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderPaymentService {

    private static final long ORDER_LOCK_WAIT_SECONDS = 3L;

    private final OrderMapper orderMapper;
    private final OrderQueryService orderQueryService;
    private final OrderLifecycleService orderLifecycleService;
    private final OrderRefundService orderRefundService;
    private final PayClient payClient;
    private final OrderProperties orderProperties;
    private final ServiceLockTool serviceLockTool;
    private final MeterRegistry meterRegistry;

    /**
     * 发起支付，与 cancel / payCheck 共用同一把订单锁。
     */
    @ServiceLock(name = UPDATE_ORDER_STATUS_LOCK, keys = {"#orderPayDto.orderNumber"})
    public String pay(OrderPayDto orderPayDto) {
        Long orderNumber = orderPayDto.getOrderNumber();
        Order order = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class)
                .eq(Order::getOrderNumber, orderNumber));
        if (Objects.isNull(order)) {
            throw new TicketFlowFrameException(BaseCode.ORDER_NOT_EXIST);
        }
        // 归属校验必须早于状态判断，避免错误码泄露他人订单状态。
        orderQueryService.assertOrderOwnership(order);
        if (Objects.equals(order.getOrderStatus(), OrderStatus.CANCEL.getCode())) {
            throw new TicketFlowFrameException(BaseCode.ORDER_CANCEL);
        }
        if (Objects.equals(order.getOrderStatus(), OrderStatus.PAY.getCode())) {
            throw new TicketFlowFrameException(BaseCode.ORDER_PAY);
        }
        if (Objects.equals(order.getOrderStatus(), OrderStatus.REFUND.getCode())) {
            throw new TicketFlowFrameException(BaseCode.ORDER_REFUND);
        }
        if (Objects.equals(order.getOrderStatus(), OrderStatus.REFUNDING.getCode())) {
            throw new TicketFlowFrameException(BaseCode.ORDER_REFUNDING);
        }
        if (orderPayDto.getPrice().compareTo(order.getOrderPrice()) != 0) {
            throw new TicketFlowFrameException(BaseCode.PAY_PRICE_NOT_EQUAL_ORDER_PRICE);
        }
        PayChannel payChannel = PayChannel.getByValue(orderPayDto.getChannel());
        if (Objects.nonNull(payChannel)) {
            Order updateOrder = new Order();
            updateOrder.setPayOrderType(payChannel.getCode());
            try {
                orderMapper.update(updateOrder, Wrappers.lambdaUpdate(Order.class)
                        .eq(Order::getOrderNumber, orderNumber));
            } catch (Exception e) {
                // 辅助对账字段写失败不能阻断支付。
                log.error("支付渠道落库失败 orderNumber : {} channel : {}", orderNumber,
                        orderPayDto.getChannel(), e);
            }
        }
        PayDto payDto = getPayDto(orderPayDto, orderNumber);
        ApiResponse<String> payResponse = payClient.commonPay(payDto);
        if (!Objects.equals(payResponse.getCode(), BaseCode.SUCCESS.getCode())) {
            throw new TicketFlowFrameException(payResponse);
        }
        return payResponse.getData();
    }

    private PayDto getPayDto(OrderPayDto orderPayDto, Long orderNumber) {
        PayDto payDto = new PayDto();
        payDto.setOrderNumber(String.valueOf(orderNumber));
        payDto.setPayBillType(orderPayDto.getPayBillType());
        payDto.setSubject(orderPayDto.getSubject());
        payDto.setChannel(orderPayDto.getChannel());
        payDto.setPlatform(orderPayDto.getPlatform());
        payDto.setPrice(orderPayDto.getPrice());
        payDto.setNotifyUrl(orderProperties.getOrderPayNotifyUrl());
        payDto.setReturnUrl(orderProperties.getOrderPayReturnUrl());
        return payDto;
    }

    /**
     * 支付后订单检查，以订单编号加锁，防止多次更新。
     */
    @ServiceLock(name = UPDATE_ORDER_STATUS_LOCK, keys = {"#orderPayCheckDto.orderNumber"})
    public OrderPayCheckVo payCheck(OrderPayCheckDto orderPayCheckDto) {
        OrderPayCheckVo orderPayCheckVo = new OrderPayCheckVo();
        Order order = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class)
                .eq(Order::getOrderNumber, orderPayCheckDto.getOrderNumber()));
        if (Objects.isNull(order)) {
            throw new TicketFlowFrameException(BaseCode.ORDER_NOT_EXIST);
        }
        // 归属校验必须早于视图复制与渠道核对，避免泄露他人订单或触发他人退款。
        orderQueryService.assertOrderOwnership(order);
        BeanUtil.copyProperties(order, orderPayCheckVo);
        if (Objects.equals(order.getOrderStatus(), OrderStatus.REFUNDING.getCode())) {
            return orderPayCheckVo;
        }
        if (Objects.equals(order.getOrderStatus(), OrderStatus.CANCEL.getCode())) {
            String channel = Optional.ofNullable(PayChannel.getRc(orderPayCheckDto.getPayChannelType()))
                    .map(PayChannel::getValue)
                    .orElseThrow(() -> new TicketFlowFrameException(BaseCode.PAY_CHANNEL_NOT_EXIST));

            TradeCheckDto tradeCheckDto = new TradeCheckDto();
            tradeCheckDto.setOutTradeNo(String.valueOf(orderPayCheckDto.getOrderNumber()));
            tradeCheckDto.setChannel(channel);
            ApiResponse<TradeCheckVo> tradeCheckVoApiResponse = payClient.tradeCheck(tradeCheckDto);
            boolean needRefund = Objects.equals(tradeCheckVoApiResponse.getCode(), BaseCode.SUCCESS.getCode())
                    && Objects.nonNull(tradeCheckVoApiResponse.getData())
                    && tradeCheckVoApiResponse.getData().isSuccess()
                    && Objects.equals(tradeCheckVoApiResponse.getData().getPayBillStatus(),
                    PayBillStatus.PAY.getCode());
            if (needRefund && orderRefundService.refundClosedOrder(
                    String.valueOf(order.getOrderNumber()), order.getOrderPrice(), channel)) {
                orderPayCheckVo.setOrderStatus(OrderStatus.REFUND.getCode());
                orderPayCheckVo.setRefundOrderTime(DateUtils.now());
            }
            return orderPayCheckVo;
        }

        String channel = Optional.ofNullable(PayChannel.getRc(orderPayCheckDto.getPayChannelType()))
                .map(PayChannel::getValue)
                .orElseThrow(() -> new TicketFlowFrameException(BaseCode.PAY_CHANNEL_NOT_EXIST));
        TradeCheckDto tradeCheckDto = new TradeCheckDto();
        tradeCheckDto.setOutTradeNo(String.valueOf(orderPayCheckDto.getOrderNumber()));
        tradeCheckDto.setChannel(channel);
        ApiResponse<TradeCheckVo> tradeCheckVoApiResponse = payClient.tradeCheck(tradeCheckDto);
        if (!Objects.equals(tradeCheckVoApiResponse.getCode(), BaseCode.SUCCESS.getCode())) {
            throw new TicketFlowFrameException(tradeCheckVoApiResponse);
        }
        TradeCheckVo tradeCheckVo = Optional.ofNullable(tradeCheckVoApiResponse.getData())
                .orElseThrow(() -> new TicketFlowFrameException(BaseCode.PAY_BILL_NOT_EXIST));
        if (!tradeCheckVo.isSuccess()) {
            throw new TicketFlowFrameException(BaseCode.PAY_TRADE_CHECK_ERROR);
        }
        Integer payBillStatus = tradeCheckVo.getPayBillStatus();
        if (!Objects.equals(order.getOrderStatus(), payBillStatus)) {
            if (Objects.equals(payBillStatus, PayBillStatus.PAY.getCode())) {
                settleObservedOrderStatus(orderPayCheckVo, order.getOrderNumber(), OrderStatus.PAY, channel);
            } else if (Objects.equals(payBillStatus, PayBillStatus.CANCEL.getCode())) {
                settleObservedOrderStatus(orderPayCheckVo, order.getOrderNumber(), OrderStatus.CANCEL, channel);
            }
        }
        return orderPayCheckVo;
    }

    /**
     * 视图不能比数据库超前：落库成功才更新视图，并发变更按数据库最新状态回显，执行失败如实报错。
     */
    private void settleObservedOrderStatus(OrderPayCheckVo orderPayCheckVo, Long orderNumber,
                                           OrderStatus targetStatus, String channel) {
        try {
            orderLifecycleService.updateOrderRelatedData(orderNumber, targetStatus);
        } catch (Exception e) {
            if (isOrderStatusAlreadyChanged(e)) {
                log.info("payCheck 订单状态已被另一条流程变更，按数据库最新状态回显 orderNumber : {} 渠道状态 : {}",
                        orderNumber, targetStatus);
                BusinessMetrics.increment(meterRegistry, Metrics.ORDER_PAY_CHECK_TOTAL,
                        Metrics.RESULT, Metrics.RESULT_CONCURRENT);
                settleWhenOrderStatusChanged(orderNumber, channel);
                refreshOrderPayCheckVo(orderPayCheckVo, orderNumber);
                return;
            }
            log.error("payCheck 渠道已确认状态但订单状态落库失败 orderNumber : {} 目标状态 : {}",
                    orderNumber, targetStatus, e);
            BusinessMetrics.increment(meterRegistry, Metrics.ORDER_PAY_CHECK_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_FAIL);
            if (e instanceof TicketFlowFrameException ticketFlowFrameException) {
                throw ticketFlowFrameException;
            }
            throw new TicketFlowFrameException(BaseCode.ORDER_STATUS_UPDATE_ERROR.getCode(),
                    BaseCode.ORDER_STATUS_UPDATE_ERROR.getMsg(), e);
        }
        orderPayCheckVo.setOrderStatus(targetStatus.getCode());
        if (Objects.equals(targetStatus, OrderStatus.PAY)) {
            orderPayCheckVo.setPayOrderTime(DateUtils.now());
        } else {
            orderPayCheckVo.setCancelOrderTime(DateUtils.now());
        }
        BusinessMetrics.increment(meterRegistry, Metrics.ORDER_PAY_CHECK_TOTAL,
                Metrics.RESULT, Metrics.RESULT_SUCCESS);
    }

    /**
     * 按数据库最新状态重写返回视图（并发仲裁后使用）。
     */
    private void refreshOrderPayCheckVo(OrderPayCheckVo orderPayCheckVo, Long orderNumber) {
        Order latest;
        try {
            latest = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class)
                    .eq(Order::getOrderNumber, orderNumber));
        } catch (Exception e) {
            log.error("payCheck 状态被并发变更后重新读取订单失败 orderNumber : {}", orderNumber, e);
            return;
        }
        if (Objects.isNull(latest)) {
            log.error("payCheck 状态被并发变更但订单已不存在 orderNumber : {}", orderNumber);
            return;
        }
        orderPayCheckVo.setOrderStatus(latest.getOrderStatus());
        orderPayCheckVo.setPayOrderTime(latest.getPayOrderTime());
        orderPayCheckVo.setCancelOrderTime(latest.getCancelOrderTime());
        orderPayCheckVo.setRefundOrderTime(latest.getRefundOrderTime());
    }

    /**
     * 支付宝异步通知：先验签、再锁订单、最后做本地状态迁移或退款。
     */
    public String alipayNotify(HttpServletRequest request) {
        Map<String, String> params = new HashMap<>(256);
        if (request instanceof final CustomizeRequestWrapper customizeRequestWrapper) {
            String requestBody = customizeRequestWrapper.getRequestBody();
            params = StringUtil.convertQueryStringToMap(requestBody);
        }
        log.info("收到支付宝回调通知 params : {}", JSON.toJSONString(params));
        String rawOutTradeNo = params.get("out_trade_no");
        if (StringUtil.isEmpty(rawOutTradeNo)) {
            return ALIPAY_NOTIFY_FAILURE_RESULT;
        }
        if (parseOrderNumber(rawOutTradeNo) == null) {
            log.error("支付宝回调订单号格式错误 outTradeNo : {}", rawOutTradeNo);
            return ALIPAY_NOTIFY_FAILURE_RESULT;
        }

        NotifyDto notifyDto = new NotifyDto();
        notifyDto.setChannel(PayChannel.ALIPAY.getValue());
        notifyDto.setParams(params);
        ApiResponse<NotifyVo> notifyResponse = payClient.notify(notifyDto);
        if (Objects.isNull(notifyResponse)) {
            log.error("pay服务支付宝回调对账响应为空 dto : {}", JSON.toJSONString(notifyDto));
            return ALIPAY_NOTIFY_FAILURE_RESULT;
        }
        if (!Objects.equals(notifyResponse.getCode(), BaseCode.SUCCESS.getCode())) {
            log.error("pay服务支付宝回调验签/处理失败 dto : {} response : {}",
                    JSON.toJSONString(notifyDto), JSON.toJSONString(notifyResponse));
            return ALIPAY_NOTIFY_FAILURE_RESULT;
        }
        NotifyVo notifyVo = notifyResponse.getData();
        if (Objects.isNull(notifyVo)) {
            log.error("支付宝回调对账返回数据为空 notifyDto : {}", JSON.toJSONString(notifyDto));
            return ALIPAY_NOTIFY_FAILURE_RESULT;
        }

        String verifiedOutTradeNo = notifyVo.getOutTradeNo();
        if (StringUtil.isEmpty(verifiedOutTradeNo)) {
            verifiedOutTradeNo = rawOutTradeNo;
        } else if (!Objects.equals(verifiedOutTradeNo, rawOutTradeNo)) {
            log.error("支付宝回调请求单号与验签单号不一致 rawOutTradeNo : {} verifiedOutTradeNo : {}",
                    rawOutTradeNo, verifiedOutTradeNo);
            return ALIPAY_NOTIFY_FAILURE_RESULT;
        }

        Long orderNumber = parseOrderNumber(verifiedOutTradeNo);
        if (orderNumber == null) {
            log.error("支付宝回调验签订单号格式错误 verifiedOutTradeNo : {}", verifiedOutTradeNo);
            return ALIPAY_NOTIFY_FAILURE_RESULT;
        }

        RLock lock = serviceLockTool.getLock(LockType.Reentrant, UPDATE_ORDER_STATUS_LOCK,
                new String[]{verifiedOutTradeNo});
        if (!tryLockOrderLock(lock, verifiedOutTradeNo)) {
            return ALIPAY_NOTIFY_FAILURE_RESULT;
        }
        try {
            Order order = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class)
                    .eq(Order::getOrderNumber, orderNumber));
            if (Objects.isNull(order)) {
                throw new TicketFlowFrameException(BaseCode.ORDER_NOT_EXIST);
            }
            if (Objects.equals(order.getOrderStatus(), OrderStatus.CANCEL.getCode())) {
                if (!ALIPAY_NOTIFY_SUCCESS_RESULT.equals(notifyVo.getPayResult())) {
                    log.error("支付宝回调对账未确认支付，暂不退款 orderNumber : {} payResult : {}",
                            orderNumber, notifyVo.getPayResult());
                    return ALIPAY_NOTIFY_FAILURE_RESULT;
                }
                return orderRefundService.refundClosedOrder(verifiedOutTradeNo, order.getOrderPrice(),
                        PayChannel.ALIPAY.getValue())
                        ? ALIPAY_NOTIFY_SUCCESS_RESULT : ALIPAY_NOTIFY_FAILURE_RESULT;
            }
            if (Objects.equals(order.getOrderStatus(), OrderStatus.REFUNDING.getCode())) {
                log.warn("支付回调到达退款中订单，忽略状态回写 orderNumber : {}", orderNumber);
                return ALIPAY_NOTIFY_SUCCESS_RESULT;
            }
            if (ALIPAY_NOTIFY_SUCCESS_RESULT.equals(notifyVo.getPayResult())) {
                try {
                    orderLifecycleService.updateOrderRelatedData(orderNumber, OrderStatus.PAY);
                } catch (Exception e) {
                    return settlePayCallbackFailure(e, orderNumber, PayChannel.ALIPAY.getValue(),
                            ALIPAY_NOTIFY_SUCCESS_RESULT, ALIPAY_NOTIFY_FAILURE_RESULT);
                }
            }
            return notifyVo.getPayResult();
        } finally {
            if (lock != null && lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 用带等待上限的方式拿订单锁，拿不到就交给渠道重试。
     */
    private boolean tryLockOrderLock(RLock lock, String outTradeNo) {
        try {
            if (lock.tryLock(ORDER_LOCK_WAIT_SECONDS, TimeUnit.SECONDS)) {
                return true;
            }
            log.warn("支付回调等待订单锁超时，交由渠道重试 outTradeNo : {}", outTradeNo);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("支付回调等待订单锁被中断，交由渠道重试 outTradeNo : {}", outTradeNo, e);
        } catch (Exception e) {
            log.error("支付回调获取订单锁异常，交由渠道重试 outTradeNo : {}", outTradeNo, e);
        }
        return false;
    }

    private static Long parseOrderNumber(String outTradeNo) {
        if (StringUtil.isEmpty(outTradeNo)) {
            return null;
        }
        try {
            return Long.parseLong(outTradeNo.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 判断异常是否属于订单状态已被另一条流程改掉的正常并发仲裁结果。
     */
    private boolean isOrderStatusAlreadyChanged(Exception e) {
        if (!(e instanceof TicketFlowFrameException ticketFlowFrameException)) {
            return false;
        }
        Integer code = ticketFlowFrameException.getCode();
        return Objects.equals(code, BaseCode.ORDER_STATUS_CHANGED.getCode())
                || Objects.equals(code, BaseCode.ORDER_CANCEL.getCode())
                || Objects.equals(code, BaseCode.ORDER_PAY.getCode())
                || Objects.equals(code, BaseCode.ORDER_REFUND.getCode());
    }

    /**
     * 支付回调状态更新失败时的统一收尾。
     */
    private String settlePayCallbackFailure(Exception e, Long orderNumber, String channel,
                                            String successResult, String failureResult) {
        if (isOrderStatusAlreadyChanged(e)) {
            return settleWhenOrderStatusChanged(orderNumber, channel) ? successResult : failureResult;
        }
        log.error("支付回调更新订单状态失败，等待渠道重试 orderNumber : {} channel : {}", orderNumber, channel, e);
        return failureResult;
    }

    /**
     * 订单已不在未支付状态：已取消则退款，其他已处理状态按成功应答。
     */
    private boolean settleWhenOrderStatusChanged(Long orderNumber, String channel) {
        Order latest;
        try {
            latest = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class)
                    .eq(Order::getOrderNumber, orderNumber));
        } catch (Exception e) {
            log.error("支付回调状态已被变更后查询订单失败 orderNumber : {}", orderNumber, e);
            return false;
        }
        if (Objects.isNull(latest)) {
            log.error("支付回调状态已被变更但订单不存在 orderNumber : {}", orderNumber);
            return false;
        }
        if (Objects.equals(latest.getOrderStatus(), OrderStatus.CANCEL.getCode())) {
            log.warn("支付已到账但订单已被取消，进入退款 orderNumber : {} channel : {}", orderNumber, channel);
            return orderRefundService.refundClosedOrder(String.valueOf(orderNumber), latest.getOrderPrice(), channel);
        }
        log.info("支付回调状态已被变更，订单当前状态 {} orderNumber : {}",
                latest.getOrderStatus(), orderNumber);
        return true;
    }
}
