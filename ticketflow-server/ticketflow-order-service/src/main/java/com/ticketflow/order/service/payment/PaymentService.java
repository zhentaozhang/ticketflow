package com.ticketflow.order.service.payment;

import com.ticketflow.order.service.order.OrderLifecycleService;
import com.ticketflow.order.service.order.OrderQueryService;
import com.ticketflow.order.service.refund.RefundService;

import cn.hutool.core.bean.BeanUtil;
import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.contract.client.PayClient;
import com.ticketflow.api.ApiResponse;
import com.ticketflow.order.config.OrderProperties;
import com.ticketflow.contract.dto.NotifyDto;
import com.ticketflow.order.dto.OrderPayCheckDto;
import com.ticketflow.order.dto.OrderPayDto;
import com.ticketflow.contract.dto.PayDto;
import com.ticketflow.contract.dto.TradeCheckDto;
import com.ticketflow.order.entity.Order;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.PayBillStatus;
import com.ticketflow.enums.PayChannel;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.redisson.lock.LockType;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.request.CustomizeRequestWrapper;
import com.ticketflow.util.DateUtils;
import com.ticketflow.util.StringUtil;
import com.ticketflow.contract.vo.NotifyVo;
import com.ticketflow.order.vo.OrderPayCheckVo;
import com.ticketflow.contract.vo.TradeCheckVo;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static com.ticketflow.constant.Constant.ALIPAY_NOTIFY_FAILURE_RESULT;
import static com.ticketflow.constant.Constant.ALIPAY_NOTIFY_SUCCESS_RESULT;
import static com.ticketflow.constant.DistributedLockConstants.UPDATE_ORDER_STATUS_LOCK;

/**
 * 支付发起、支付结果核对与支付宝回调编排。
 * <p>
 * 订单归属、渠道验签、本地状态 CAS、并发仲裁和退款收尾保持原有顺序；
 * 真正的状态迁移统一委托 {@link OrderLifecycleService}，由其保证事务和 afterCommit 边界。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentService {

    /** 获取订单分布式锁的等待上限：超时快速失败，避免请求线程长时间挂起。 */
    private static final long ORDER_LOCK_WAIT_SECONDS = 3L;
    /** 发起支付沿用原注解的等待上限，避免锁超时语义变化。 */
    private static final long PAY_LOCK_WAIT_SECONDS = 10L;

    private final OrderMapper orderMapper;
    private final OrderQueryService orderQueryService;
    private final OrderLifecycleService orderLifecycleService;
    private final RefundService refundService;
    private final PayClient payClient;
    private final OrderProperties orderProperties;
    private final ServiceLockTool serviceLockTool;
    private final MeterRegistry meterRegistry;

    /**
     * 发起支付：锁内只做订单校验和渠道类型落库，渠道调用移到锁外。
     * <p>
     * 渠道调用可能持续数百毫秒到数秒，放在订单锁内会把 cancel / payCheck 一起堵住。
     * 释放锁后如果订单被取消，支付回调会走既有的“已取消订单 → 自动退款”路径；
     * pay-service 自己仍以 outOrderNo 加锁，重复调起不会产生两笔成功账单。
     *
     * @throws TicketFlowFrameException 订单不存在/已取消/已支付，或支付服务返回失败（透传其错误码）
     * @throws IllegalStateException    获取订单支付锁超时
     */
    public String pay(OrderPayDto orderPayDto) {
        Long orderNumber = orderPayDto.getOrderNumber();
        RLock lock = serviceLockTool.getLock(LockType.Reentrant, UPDATE_ORDER_STATUS_LOCK,
                new String[]{String.valueOf(orderNumber)});
        PayDto payDto;
        if (!tryLockOrderLock(lock, String.valueOf(orderNumber), PAY_LOCK_WAIT_SECONDS)) {
            throw new IllegalStateException("获取订单支付锁失败，请稍后重试");
        }
        try {
            payDto = preparePay(orderPayDto, orderNumber);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
        ApiResponse<String> payResponse = payClient.commonPay(payDto);
        if (!Objects.equals(payResponse.getCode(), BaseCode.SUCCESS.getCode())) {
            throw new TicketFlowFrameException(payResponse);
        }
        return payResponse.getData();
    }

    /**
     * 支付锁内的校验/落库段；不包含任何远程渠道调用。
     */
    private PayDto preparePay(OrderPayDto orderPayDto, Long orderNumber) {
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
        return getPayDto(orderPayDto, orderNumber);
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
     * 支付后订单检查。
     * <p>
     * <b>为什么不能用 {@code @ServiceLock} 包整个方法</b>：渠道查询（{@code tradeCheck}）是一次
     * 数百毫秒到数秒的远程调用，放在订单锁内会把 cancel / 回调 / 其它实例的 payCheck 全部堵住。
     * 锁只用来降冲突，真正的正确性来自"锁内重读 + 状态机校验 + 条件更新"——这三步一步都不能省。
     * <p>
     * 顺序：
     * <ol>
     *   <li><b>无锁</b>读订单，终态（退款中/已取消）直接返回，不必进锁；</li>
     *   <li><b>锁外</b>查渠道；</li>
     *   <li>需要落状态时才进锁，锁内<b>重读</b>订单、校验状态机、再做条件更新；</li>
     *   <li>锁内重读发现状态已被别人改掉，按数据库最新状态回显（并发仲裁）。</li>
     * </ol>
     * 这样渠道慢的时候，锁持有时间从"渠道耗时"降到"一次重读 + 一次 UPDATE"。
     * @throws TicketFlowFrameException 订单不存在（{@code ORDER_NOT_EXIST}）
     */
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
        String channel = Optional.ofNullable(PayChannel.getRc(orderPayCheckDto.getPayChannelType()))
                .map(PayChannel::getValue)
                .orElseThrow(() -> new TicketFlowFrameException(BaseCode.PAY_CHANNEL_NOT_EXIST));
        if (Objects.equals(order.getOrderStatus(), OrderStatus.CANCEL.getCode())) {
            // 已取消：查一眼渠道，收了钱就退款。refundClosedOrder 自带幂等键，可以完全放在锁外。
            if (needRefundForClosedOrder(orderPayCheckDto, channel)
                    && refundService.refundClosedOrder(
                    String.valueOf(order.getOrderNumber()), order.getOrderPrice(), channel)) {
                orderPayCheckVo.setOrderStatus(OrderStatus.REFUND.getCode());
                orderPayCheckVo.setRefundOrderTime(DateUtils.now());
            }
            return orderPayCheckVo;
        }

        // 锁外查渠道：这是整个方法里最慢的一步，绝不能持有订单锁。
        TradeCheckVo tradeCheckVo = queryTradeCheck(orderPayCheckDto, channel);
        Integer payBillStatus = tradeCheckVo.getPayBillStatus();
        // 账单进入「退款中」时，订单不能再被按支付/取消去推进：
        // 钱正在退回用户手里，此时若把订单推成 PAY 或 CANCEL 都会与退款链路打架。
        // 注意这里必须早于下面的「订单状态与账单状态相等就返回」——两者 REFUNDING 同值(5)，
        // 但订单侧可能还没跟上账单侧（退款由 pay-service 发起，订单侧靠确认任务收尾），
        // 相等判断会掩盖「账单已在退、订单还停在 PAY」这个真实待收敛状态。
        if (Objects.equals(payBillStatus, PayBillStatus.REFUNDING.getCode())) {
            log.info("账单退款中，订单状态等待退款确认任务收敛 orderNumber : {}", order.getOrderNumber());
            return orderPayCheckVo;
        }
        // 用显式映射而不是直接比较两个枚举的数值：两者码值当前恰好对齐（1/2/3/4/5），
        // 但任何一方新增或重排状态都会静默算错——不报错、不为 null，只是判成"已一致"或"不一致"。
        PayBillStatus observedBillStatus = PayBillStatus.getRc(payBillStatus);
        OrderStatus equivalentOrderStatus = observedBillStatus == null
                ? null : observedBillStatus.toOrderStatus();
        if (equivalentOrderStatus != null && Objects.equals(order.getOrderStatus(), equivalentOrderStatus.getCode())) {
            return orderPayCheckVo;
        }
        if (Objects.equals(payBillStatus, PayBillStatus.PAY.getCode())) {
            settleObservedOrderStatus(orderPayCheckVo, order.getOrderNumber(), OrderStatus.PAY, channel);
        } else if (Objects.equals(payBillStatus, PayBillStatus.CANCEL.getCode())) {
            settleObservedOrderStatus(orderPayCheckVo, order.getOrderNumber(), OrderStatus.CANCEL, channel);
        }
        return orderPayCheckVo;
    }

    /**
     * 内部支付补偿：渠道确认已收款，但订单仍停在未支付时，主动把订单收敛到正确状态。
     * <p>
     * 这条入口不依赖前端轮询，也不校验请求归属，只给超时关单等内部任务调用。成功语义是
     * 「这笔钱已经被订单侧认领」：已支付/退款中/已退单都算收敛；已取消则必须在锁外发起退款，
     * 不能把一笔已收款的订单继续留在取消态。
     * <p>
     * 锁内只做重读 + 状态机迁移，渠道退款调用在释放锁之后执行。
     *
     * @return true 表示订单已经收敛或无需再处理；false 表示本轮失败，调用方应保留告警并下轮重试
     */
    public boolean convergePaidOrder(Long orderNumber) {
        RLock lock = serviceLockTool.getLock(LockType.Reentrant, UPDATE_ORDER_STATUS_LOCK,
                new String[]{String.valueOf(orderNumber)});
        if (!tryLockOrderLock(lock, String.valueOf(orderNumber), ORDER_LOCK_WAIT_SECONDS)) {
            return false;
        }
        boolean refundCancelledOrder = false;
        BigDecimal refundAmount = null;
        String refundChannel = null;
        boolean converged;
        try {
            Order latest = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class)
                    .eq(Order::getOrderNumber, orderNumber));
            if (Objects.isNull(latest)) {
                log.error("支付补偿：订单不存在 orderNumber : {}", orderNumber);
                return false;
            }
            if (Objects.equals(latest.getOrderStatus(), OrderStatus.PAY.getCode())
                    || Objects.equals(latest.getOrderStatus(), OrderStatus.REFUNDING.getCode())
                    || Objects.equals(latest.getOrderStatus(), OrderStatus.REFUND.getCode())) {
                converged = true;
            } else if (Objects.equals(latest.getOrderStatus(), OrderStatus.CANCEL.getCode())) {
                PayChannel payChannel = PayChannel.getRc(latest.getPayOrderType());
                if (Objects.isNull(payChannel)) {
                    log.error("支付补偿：已取消订单缺少可退款的支付渠道 orderNumber : {}", orderNumber);
                    return false;
                }
                refundCancelledOrder = true;
                refundAmount = latest.getOrderPrice();
                refundChannel = payChannel.getValue();
                converged = true;
            } else if (!Objects.equals(latest.getOrderStatus(), OrderStatus.NO_PAY.getCode())) {
                log.error("支付补偿：订单状态无法按已收款收敛 orderNumber : {} status : {}",
                        orderNumber, latest.getOrderStatus());
                converged = false;
            } else {
                orderLifecycleService.updateOrderRelatedData(orderNumber, OrderStatus.PAY);
                log.warn("支付补偿：渠道已确认收款，订单已从未支付补正为已支付 orderNumber : {}", orderNumber);
                converged = true;
            }
        } catch (Exception e) {
            if (isOrderStatusAlreadyChanged(e)) {
                log.info("支付补偿：订单状态已被另一条流程变更 orderNumber : {}", orderNumber);
                converged = true;
            } else {
                log.error("支付补偿：订单状态落库失败，保留告警等待下轮重试 orderNumber : {}", orderNumber, e);
                converged = false;
            }
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
        if (refundCancelledOrder) {
            // 远程退款必须在释放订单锁之后执行。
            return refundService.refundClosedOrder(String.valueOf(orderNumber), refundAmount, refundChannel);
        }
        return converged;
    }

    /**
     * 已取消订单是否需要退款：渠道确认收款才退。
     */
    private boolean needRefundForClosedOrder(OrderPayCheckDto orderPayCheckDto, String channel) {
        TradeCheckDto tradeCheckDto = new TradeCheckDto();
        tradeCheckDto.setOutTradeNo(String.valueOf(orderPayCheckDto.getOrderNumber()));
        tradeCheckDto.setChannel(channel);
        ApiResponse<TradeCheckVo> response = payClient.tradeCheck(tradeCheckDto);
        return Objects.equals(response.getCode(), BaseCode.SUCCESS.getCode())
                && Objects.nonNull(response.getData())
                && response.getData().isSuccess()
                && Objects.equals(response.getData().getPayBillStatus(), PayBillStatus.PAY.getCode());
    }

    /**
     * 查询渠道交易状态并做基本校验（锁外调用）。
     */
    private TradeCheckVo queryTradeCheck(OrderPayCheckDto orderPayCheckDto, String channel) {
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
        return tradeCheckVo;
    }

    /**
     * 视图不能比数据库超前：落库成功才更新视图，并发变更按数据库最新状态回显，执行失败如实报错。
     * <p>
     * 锁只覆盖"重读 + 状态机校验 + 条件更新"这一小段：渠道查询已经在锁外做完了。
     * 重读是必需的——渠道查询那几百毫秒里，订单可能已经被回调或关单任务改掉，
     * 直接按第一次读到的状态做迁移会撞上 {@code ORDER_STATUS_CHANGED}，把一次正常并发记成失败。
     */
    private void settleObservedOrderStatus(OrderPayCheckVo orderPayCheckVo, Long orderNumber,
                                           OrderStatus targetStatus, String channel) {
        RLock lock = serviceLockTool.getLock(LockType.Reentrant, UPDATE_ORDER_STATUS_LOCK,
                new String[]{String.valueOf(orderNumber)});
        if (!tryLockOrderLock(lock, String.valueOf(orderNumber), ORDER_LOCK_WAIT_SECONDS)) {
            // 拿不到锁说明另一条流程正在改这笔订单：按数据库最新状态回显，不重试也不报错
            BusinessMetrics.increment(meterRegistry, Metrics.ORDER_PAY_CHECK_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_CONCURRENT);
            settleWhenOrderStatusChanged(orderNumber, channel);
            refreshOrderPayCheckVo(orderPayCheckVo, orderNumber);
            return;
        }
        try {
            settleObservedOrderStatusInLock(orderPayCheckVo, orderNumber, targetStatus, channel);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    private void settleObservedOrderStatusInLock(OrderPayCheckVo orderPayCheckVo, Long orderNumber,
                                                 OrderStatus targetStatus, String channel) {
        try {
            // 锁内重读：以"现在的"状态为准，而不是渠道查询之前的那个快照
            Order latest = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class)
                    .eq(Order::getOrderNumber, orderNumber));
            if (Objects.isNull(latest)) {
                throw new TicketFlowFrameException(BaseCode.ORDER_NOT_EXIST);
            }
            if (Objects.equals(latest.getOrderStatus(), targetStatus.getCode())) {
                // 已经被别人改成目标状态：直接按数据库最新值回显，不再走一次必然失败的 CAS。
                // 时间字段必须从 latest 取——视图不能凭空捏造一个"刚刚支付/刚刚取消"的时间。
                refreshOrderPayCheckVo(orderPayCheckVo, orderNumber);
                BusinessMetrics.increment(meterRegistry, Metrics.ORDER_PAY_CHECK_TOTAL,
                        Metrics.RESULT, Metrics.RESULT_CONCURRENT);
                return;
            }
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
     * @throws TicketFlowFrameException 订单不存在（{@code ORDER_NOT_EXIST}）
     */
    public String alipayNotify(HttpServletRequest request) {
        Map<String, String> params = new HashMap<>(256);
        if (request instanceof final CustomizeRequestWrapper customizeRequestWrapper) {
            String requestBody = customizeRequestWrapper.getRequestBody();
            params = StringUtil.convertQueryStringToMap(requestBody);
        } else {
            // body 没有被包装 = RequestWrapperFilter 没命中这个 URI，params 必然是空的，
            // 后面只会返回 failure 且日志里是一对空花括号。这里必须把根因打出来。
            log.error("支付宝回调 body 未被缓存包装，请检查 RequestWrapperFilter 的路径判定 uri={}",
                    request.getRequestURI());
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

        // 声明为可变：CANCEL 分支要在调渠道**之前**先释放锁（远程调用不能持锁）
        RLock lock = serviceLockTool.getLock(LockType.Reentrant, UPDATE_ORDER_STATUS_LOCK,
                new String[]{verifiedOutTradeNo});
        if (!tryLockOrderLock(lock, verifiedOutTradeNo, ORDER_LOCK_WAIT_SECONDS)) {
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
                // 锁内只判定"要不要退"，然后**先释放锁**再调退款。
                // refundClosedOrder 内部会调 pay-service 进而调渠道，那是最慢的一步；
                // 不能在订单锁里调退款：渠道一慢，这笔订单的支付回调、取消、其它实例的
                // 状态推进全部排队等这把锁。PAY 与 CANCEL 分支都必须在锁外调渠道。
                //
                // 先把金额取出来（锁内读的值才是权威），再显式解锁，最后在锁外发起退款。
                BigDecimal closedOrderAmount = order.getOrderPrice();
                if (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
                lock = null;
                return refundService.refundClosedOrder(verifiedOutTradeNo, closedOrderAmount,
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
    private boolean tryLockOrderLock(RLock lock, String outTradeNo, long waitSeconds) {
        try {
            if (lock.tryLock(waitSeconds, TimeUnit.SECONDS)) {
                return true;
            }
            log.warn("等待订单锁超时，交由调用方重试 outTradeNo : {}", outTradeNo);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("等待订单锁被中断，交由调用方重试 outTradeNo : {}", outTradeNo, e);
        } catch (Exception e) {
            log.error("获取订单锁异常，交由调用方重试 outTradeNo : {}", outTradeNo, e);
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
            return refundService.refundClosedOrder(String.valueOf(orderNumber), latest.getOrderPrice(), channel);
        }
        log.info("支付回调状态已被变更，订单当前状态 {} orderNumber : {}",
                latest.getOrderStatus(), orderNumber);
        return true;
    }
}
