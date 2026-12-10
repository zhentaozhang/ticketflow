package com.ticketflow.service;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.collection.CollectionUtil;
import com.alibaba.fastjson.JSON;
import com.ticketflow.toolkit.UidGenerator;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.ticketflow.client.PayClient;
import com.ticketflow.client.ProgramClient;
import com.ticketflow.client.UserClient;
import com.ticketflow.common.ApiResponse;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.dto.OrderCreateCommand;
import com.ticketflow.domain.OrderCreateMq;
import com.ticketflow.service.domain.ProgramSyncPayload;
import com.ticketflow.service.domain.SeatIdAndTicketUserIdDomain;
import com.ticketflow.dto.AccountOrderCountDto;
import com.ticketflow.dto.NotifyDto;
import com.ticketflow.dto.OrderCancelDto;
import com.ticketflow.dto.OrderCreateDto;
import com.ticketflow.dto.OrderGetDto;
import com.ticketflow.dto.OrderListDto;
import com.ticketflow.dto.OrderPayCheckDto;
import com.ticketflow.dto.OrderPayDto;

import com.ticketflow.dto.OrderTicketUserCreateDto;
import com.ticketflow.dto.PayDto;
import com.ticketflow.dto.ProgramOperateDataDto;
import com.ticketflow.dto.ReduceRemainNumberDto;
import com.ticketflow.dto.TicketCategoryCountDto;
import com.ticketflow.dto.TradeCheckDto;
import com.ticketflow.dto.UserGetAndTicketUserListDto;
import com.ticketflow.entity.Order;
import com.ticketflow.entity.OrderProgram;
import com.ticketflow.entity.OrderTicketUser;
import com.ticketflow.entity.OrderTicketUserAggregate;
import com.ticketflow.entity.OrderTicketUserRecord;
import com.ticketflow.constant.Constant;
import com.ticketflow.threadlocal.BaseParameterHolder;
import com.ticketflow.threadlocal.RequestIdentity;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.PayBillStatus;
import com.ticketflow.enums.PayChannel;
import com.ticketflow.enums.RecordType;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.exception.NonRetryableOrderException;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.mapper.OrderMapper;
import com.ticketflow.mapper.OrderProgramMapper;
import com.ticketflow.mapper.OrderProgramSyncMapper;
import com.ticketflow.mapper.OrderTicketUserMapper;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.redisson.repeatexecutelimit.annotion.RepeatExecuteLimit;
import com.ticketflow.request.CustomizeRequestWrapper;
import com.ticketflow.conf.OrderProperties;
import com.ticketflow.redisson.servicelock.LockType;
import com.ticketflow.redisson.servicelock.annotion.ServiceLock;
import com.ticketflow.util.DateUtils;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.util.StringUtil;
import com.ticketflow.vo.AccountOrderCountVo;
import com.ticketflow.vo.NotifyVo;
import com.ticketflow.vo.OrderGetVo;
import com.ticketflow.vo.OrderListVo;
import com.ticketflow.vo.OrderPayCheckVo;
import com.ticketflow.vo.OrderTicketInfoVo;
import com.ticketflow.vo.TicketUserInfoVo;
import com.ticketflow.vo.TicketUserVo;
import com.ticketflow.vo.TradeCheckVo;
import com.ticketflow.vo.UserAndTicketUserInfoVo;
import com.ticketflow.vo.UserGetAndTicketUserListVo;
import com.ticketflow.vo.UserInfoVo;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static com.ticketflow.constant.Constant.ALIPAY_NOTIFY_FAILURE_RESULT;
import static com.ticketflow.constant.Constant.ALIPAY_NOTIFY_SUCCESS_RESULT;
import static com.ticketflow.core.DistributedLockConstants.UPDATE_ORDER_STATUS_LOCK;
import static com.ticketflow.core.RepeatExecuteLimitConstants.CANCEL_PROGRAM_ORDER;
import static com.ticketflow.core.RepeatExecuteLimitConstants.CREATE_PROGRAM_ORDER_MQ;

/**
 * 订单服务核心逻辑，覆盖完整订单生命周期：
 * 创建（V1 同步 / V2 异步统一入口）
 * 支付回调（支付宝 notify 签名校验 → 状态流转）
 * 取消（延迟队列超时 → 状态回滚）
 * 对账（补偿记录写回、清理过期 lock 占位）
 * 管理（后台批量关闭、重置调度）
 */
@Slf4j
@Service
public class OrderService extends ServiceImpl<OrderMapper, Order> {

    /**
     * 确定性业务失败码：重试不会改变结果，直接进 DISCARD_ORDER 留痕 + 对账。
     * <p>
     * 刻意不包含 {@code CACHE_NOT_READY(40039)} 与 {@code SERVICE_LOCK_FAIL(70005)}：
     * 前者是缓存重建窗口，后者是并发争抢，两者都会在几百毫秒到几秒内自愈，
     * 按不可重试处理等于把可恢复故障变成用户丢单。
     */
    private static final Set<Integer> NON_RETRYABLE_ORDER_CODES = Set.of(
            BaseCode.SEAT_NOT_EXIST.getCode(),
            BaseCode.SEAT_LOCK.getCode(),
            BaseCode.SEAT_SOLD.getCode(),
            BaseCode.SEAT_IS_NOT_NOT_SOLD.getCode(),
            BaseCode.SEAT_IS_NOT_NOT_LOCK.getCode(),
            BaseCode.TICKET_REMAIN_NUMBER_NOT_SUFFICIENT.getCode(),
            BaseCode.TICKET_CATEGORY_NOT_EXIST_V2.getCode(),
            BaseCode.PRICE_ERROR.getCode(),
            BaseCode.ORDER_NOT_EXIST.getCode(),
            BaseCode.ORDER_CANCEL.getCode(),
            BaseCode.ORDER_PAY.getCode(),
            BaseCode.ORDER_REFUND.getCode(),
            BaseCode.ORDER_EXIST.getCode(),
            BaseCode.TICKET_USER_ORDER_NOT_EXIST.getCode(),
            BaseCode.PROGRAM_ORDER_STRATEGY_NOT_EXIST.getCode(),
            BaseCode.OPERATE_ORDER_STATUS_NOT_PERMIT.getCode(),
            BaseCode.ORDER_STATUS_CHANGED.getCode(),
            BaseCode.CAN_NOT_CANCEL.getCode()
    );

    @Autowired
    private UidGenerator uidGenerator;

    @Autowired
    private OrderMapper orderMapper;

    @Autowired
    private OrderTicketUserMapper orderTicketUserMapper;

    @Autowired
    private OrderRefundService orderRefundService;

    /**
     * 座位/余票缓存的逆向收敛（支付、取消、丢弃订单回滚）：这族逻辑只碰 Redis 与节目服务，
     * 与订单状态机无关，单独成 bean 后本类只管状态流转。
     */
    @Autowired
    private OrderProgramCacheReverseService orderProgramCacheReverseService;

    @Autowired
    private OrderTicketUserService orderTicketUserService;

    @Autowired
    private OrderTicketUserRecordService orderTicketUserRecordService;

    @Autowired
    private TicketService ticketService;

    @Autowired
    private RedisCache redisCache;

    @Autowired
    private PayClient payClient;

    @Autowired
    private UserClient userClient;

    @Autowired
    private OrderProperties orderProperties;

    @Lazy
    @Autowired
    private OrderService orderService;

    @Autowired
    private ServiceLockTool serviceLockTool;

    @Autowired
    private ProgramClient programClient;

    @Autowired
    private OrderProgramMapper orderProgramMapper;

    /**
     * 节目数据同步 outbox 的写入端：与订单状态 CAS 在同一个本地事务里登记，
     * 保证"状态改了必然留下待同步记录"，不会因为 Feign 失败/进程重启而漏掉。
     */
    @Autowired
    private OrderProgramSyncMapper orderProgramSyncMapper;

    /**
     * 节目数据同步执行端：事务提交后推一次，失败由定时任务重试。
     */
    @Autowired
    private OrderProgramSyncService orderProgramSyncService;

    /**
     * 退款/对账指标（registry 缺失时 {@link BusinessMetrics} 静默降级）
     */
    @Autowired(required = false)
    private MeterRegistry meterRegistry;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Transactional(rollbackFor = Exception.class)
    public String create(OrderCreateDto orderCreateDto) {
        return doCreate(orderCreateDto);
    }

    @Transactional(rollbackFor = Exception.class)
    public String createByMq(OrderCreateMq orderCreateMq) {
        return doCreate(orderCreateMq);
    }

    @Transactional(rollbackFor = Exception.class)
    public String doCreate(OrderCreateCommand orderCreateDomain) {
        LambdaQueryWrapper<Order> orderLambdaQueryWrapper =
                Wrappers.lambdaQuery(Order.class).eq(Order::getOrderNumber, orderCreateDomain.getOrderNumber());
        //如果订单存在了，那么直接拒绝
        Order oldOrder = orderMapper.selectOne(orderLambdaQueryWrapper);
        if (Objects.nonNull(oldOrder)) {
            throw new TicketFlowFrameException(BaseCode.ORDER_EXIST);
        }
        Order order = new Order();
        BeanUtil.copyProperties(orderCreateDomain, order);
        order.setId(uidGenerator.getUid());
        order.setDistributionMode("电子票");
        order.setTakeTicketMode("请使用购票人身份证直接入场");
        //购票人订单对象
        List<OrderTicketUser> orderTicketUserList = new ArrayList<>();
        //购票人订单记录对象
        List<OrderTicketUserRecord> orderTicketUserRecordList = new ArrayList<>();
        for (OrderTicketUserCreateDto orderTicketUserCreateDto : orderCreateDomain.getOrderTicketUserCreateDtoList()) {
            OrderTicketUser orderTicketUser = new OrderTicketUser();
            BeanUtil.copyProperties(orderTicketUserCreateDto, orderTicketUser);
            orderTicketUser.setId(uidGenerator.getUid());
            orderTicketUserList.add(orderTicketUser);

            OrderTicketUserRecord orderTicketUserRecord = new OrderTicketUserRecord();
            BeanUtil.copyProperties(orderTicketUserCreateDto, orderTicketUserRecord);
            orderTicketUserRecord.setIdentifierId(orderCreateDomain.getIdentifierId());
            orderTicketUserRecord.setTicketUserOrderId(orderTicketUser.getId());
            orderTicketUserRecord.setRecordTypeCode(RecordType.REDUCE.getCode());
            orderTicketUserRecord.setRecordTypeValue(RecordType.REDUCE.getValue());
            orderTicketUserRecordList.add(orderTicketUserRecord);
        }
        //插入主订单
        orderMapper.insert(order);
        //插入购票人订单
        orderTicketUserService.saveBatch(orderTicketUserList);
        //插入购票人订单记录
        orderTicketUserRecordService.saveBatch(orderTicketUserRecordList);
        //插入订单节目
        OrderProgram orderProgram = new OrderProgram();
        orderProgram.setId(uidGenerator.getUid());
        orderProgram.setProgramId(order.getProgramId());
        orderProgram.setOrderNumber(order.getOrderNumber());
        orderProgram.setIdentifierId(order.getIdentifierId());
        orderProgramMapper.insert(orderProgram);
        // 注意：单账号限购计数（ACCOUNT_ORDER_COUNT）已在 program-service 的 Lua 脚本中原子递增并设置 TTL，
        // 此处不再进行二次累加，彻底消除用户买票被双倍扣减限购额度的 Bug。
        return String.valueOf(order.getOrderNumber());
    }

    /**
     * 订单取消（幂等入口）。
     *
     * @RepeatExecuteLimit 防止相同 orderNumber 重复执行
     * @ServiceLock(Reentrant) 防止并发取消 + 支付同时进入
     */
    @RepeatExecuteLimit(name = CANCEL_PROGRAM_ORDER, keys = {"#orderCancelDto.orderNumber"})
    @ServiceLock(name = UPDATE_ORDER_STATUS_LOCK, keys = {"#orderCancelDto.orderNumber"})
    @Transactional(rollbackFor = Exception.class)
    public boolean cancel(OrderCancelDto orderCancelDto) {
        updateOrderRelatedData(orderCancelDto.getOrderNumber(), OrderStatus.CANCEL);
        return true;
    }

    /**
     * 发起支付。
     *
     * 与 cancel / payCheck 共用同一把订单锁（UPDATE_ORDER_STATUS_LOCK）：
     * 消除「并发支付与取消」状态下读到旧状态、对已 CANCEL 订单发起支付的竞争窗口。
     */
    @ServiceLock(name = UPDATE_ORDER_STATUS_LOCK, keys = {"#orderPayDto.orderNumber"})
    public String pay(OrderPayDto orderPayDto) {
        Long orderNumber = orderPayDto.getOrderNumber();
        LambdaQueryWrapper<Order> orderLambdaQueryWrapper =
                Wrappers.lambdaQuery(Order.class).eq(Order::getOrderNumber, orderNumber);
        Order order = orderMapper.selectOne(orderLambdaQueryWrapper);
        if (Objects.isNull(order)) {
            throw new TicketFlowFrameException(BaseCode.ORDER_NOT_EXIST);
        }
        // 归属校验必须早于状态判断：否则「不是你的单」会先返回「已取消 / 已支付 / 已退款」，
        // 错误码本身就泄露了别人的订单状态。
        assertOrderOwnership(order);
        if (Objects.equals(order.getOrderStatus(), OrderStatus.CANCEL.getCode())) {
            throw new TicketFlowFrameException(BaseCode.ORDER_CANCEL);
        }
        if (Objects.equals(order.getOrderStatus(), OrderStatus.PAY.getCode())) {
            throw new TicketFlowFrameException(BaseCode.ORDER_PAY);
        }
        if (Objects.equals(order.getOrderStatus(), OrderStatus.REFUND.getCode())) {
            throw new TicketFlowFrameException(BaseCode.ORDER_REFUND);
        }
        if (orderPayDto.getPrice().compareTo(order.getOrderPrice()) != 0) {
            throw new TicketFlowFrameException(BaseCode.PAY_PRICE_NOT_EQUAL_ORDER_PRICE);
        }
        // 发起支付时把渠道落到订单上，否则事后没有任何地方知道“这一单该找哪个渠道对账”。
        // 这也是支付对账任务能扫出“已取消但钱可能到了”的订单的前提（pay_order_type 之前一直没被写过）。
        PayChannel payChannel = PayChannel.getByValue(orderPayDto.getChannel());
        if (Objects.nonNull(payChannel)) {
            Order updateOrder = new Order();
            updateOrder.setPayOrderType(payChannel.getCode());
            try {
                orderMapper.update(updateOrder, Wrappers.lambdaUpdate(Order.class)
                        .eq(Order::getOrderNumber, orderNumber));
            } catch (Exception e) {
                // 这只是一个用于事后对账的辅助字段，写失败不能阻断支付
                log.error("支付渠道落库失败 orderNumber : {} channel : {}", orderNumber, orderPayDto.getChannel(), e);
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
     * 支付后订单检查，以订单编号加锁，防止多次更新
     *
     */
    @ServiceLock(name = UPDATE_ORDER_STATUS_LOCK, keys = {"#orderPayCheckDto.orderNumber"})
    public OrderPayCheckVo payCheck(OrderPayCheckDto orderPayCheckDto) {
        OrderPayCheckVo orderPayCheckVo = new OrderPayCheckVo();
        LambdaQueryWrapper<Order> orderLambdaQueryWrapper =
                Wrappers.lambdaQuery(Order.class).eq(Order::getOrderNumber, orderPayCheckDto.getOrderNumber());
        Order order = orderMapper.selectOne(orderLambdaQueryWrapper);
        if (Objects.isNull(order)) {
            throw new TicketFlowFrameException(BaseCode.ORDER_NOT_EXIST);
        }
        // 归属校验必须早于 copyProperties 与下面的渠道核对：
        // 1) copyProperties 会把订单主体（含购票人、金额、座位）整份带进返回视图；
        // 2) 已取消分支会按传入单号向渠道发起退款。
        // 两者都不能让非本单用户触发。
        assertOrderOwnership(order);
        BeanUtil.copyProperties(order, orderPayCheckVo);
        if (Objects.equals(order.getOrderStatus(), OrderStatus.CANCEL.getCode())) {
            String channel = Optional.ofNullable(PayChannel.getRc(orderPayCheckDto.getPayChannelType()))
                    .map(PayChannel::getValue).orElseThrow(() -> new TicketFlowFrameException(BaseCode.PAY_CHANNEL_NOT_EXIST));

            // 先核对渠道与账单状态：只有第三方已实付或账单处于 PAY 状态时才执行退款，未支付取消则直接返回
            TradeCheckDto tradeCheckDto = new TradeCheckDto();
            tradeCheckDto.setOutTradeNo(String.valueOf(orderPayCheckDto.getOrderNumber()));
            tradeCheckDto.setChannel(channel);
            ApiResponse<TradeCheckVo> tradeCheckVoApiResponse = payClient.tradeCheck(tradeCheckDto);
            boolean needRefund = false;
            if (Objects.equals(tradeCheckVoApiResponse.getCode(), BaseCode.SUCCESS.getCode())
                    && Objects.nonNull(tradeCheckVoApiResponse.getData())
                    && tradeCheckVoApiResponse.getData().isSuccess()
                    && Objects.equals(tradeCheckVoApiResponse.getData().getPayBillStatus(), PayBillStatus.PAY.getCode())) {
                needRefund = true;
            }

            if (needRefund) {
                // 退款受理 ≠ 到账：refundClosedOrder 内部会再查退款单状态，只有 refundStatus=2 才置已退单。
                // 失败时视图保持数据库的取消状态，等下一次轮询或对账任务重试（幂等键保证不会二次退款）。
                if (orderRefundService.refundClosedOrder(String.valueOf(order.getOrderNumber()),
                        order.getOrderPrice(), channel)) {
                    orderPayCheckVo.setOrderStatus(OrderStatus.REFUND.getCode());
                    orderPayCheckVo.setRefundOrderTime(DateUtils.now());
                }
            }
            return orderPayCheckVo;
        }

        String channel = Optional.ofNullable(PayChannel.getRc(orderPayCheckDto.getPayChannelType()))
                .map(PayChannel::getValue).orElseThrow(() -> new TicketFlowFrameException(BaseCode.PAY_CHANNEL_NOT_EXIST));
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
     * 把渠道已确认的状态落到本地订单，并且只在落库成功之后才更新返回视图。
     * <p>
     * 关键是<b>视图不能比数据库超前</b>，三档处理：
     * <ul>
     *   <li>落库成功：视图跟随目标状态；</li>
     *   <li>状态已被另一条流程改掉（回调/另一实例/关单任务，{@link BaseCode#ORDER_STATUS_CHANGED} 一类）：
     *       这是并发仲裁的正常结果。不能再按渠道状态回显，必须按数据库最新状态回显；
     *       若最新状态是已取消，说明钱到了、票没给，这里直接复用支付回调的收尾逻辑发起退款，
     *       不用等对账任务；</li>
     *   <li>真正的执行失败（内层事务已回滚，订单根本没动）：<b>抛异常如实报错</b>。
     *       钱已到账而订单停在未支付时若返回「已支付」，前端会显示购票成功，
     *       订单随后被关单任务取消并退款—— 用户看到的是买到了又没了。
     *       报错让调用方重试，订单最终由对账任务收敛。</li>
     * </ul>
     */
    private void settleObservedOrderStatus(OrderPayCheckVo orderPayCheckVo, Long orderNumber,
                                           OrderStatus targetStatus, String channel) {
        try {
            orderService.updateOrderRelatedData(orderNumber, targetStatus);
        } catch (Exception e) {
            if (isOrderStatusAlreadyChanged(e)) {
                log.info("payCheck 订单状态已被另一条流程变更，按数据库最新状态回显 orderNumber : {} 渠道状态 : {}",
                        orderNumber, targetStatus);
                BusinessMetrics.increment(meterRegistry, Metrics.ORDER_PAY_CHECK_TOTAL,
                        Metrics.RESULT, Metrics.RESULT_CONCURRENT);
                // 渠道说钱到了、订单却被取消：钱收了票没给，必须先退款（内部自带日志与幂等键）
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
     * 读失败时保留原视图并记日志：调用方拿到的是渠道确认前的状态，不会谎报成功。
     */
    private void refreshOrderPayCheckVo(OrderPayCheckVo orderPayCheckVo, Long orderNumber) {
        Order latest;
        try {
            latest = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class).eq(Order::getOrderNumber, orderNumber));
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
     * 支付宝支付异步通知处理。
     * <p>
     * 流程规范与 alipayNotify 对齐，彻底杜绝未验签霸占分布式锁及未验签穿透查库的安全隐患：
     * 1. 基础参数与单号格式校验（非法直接 fail-fast 应答 failure，不调 RPC、不加锁）；
     * 2. 锁外前置调 payClient.notify()：完成官方 RSA2 验签、账单存在性及金额校验、NO_PAY→PAY 账单状态幂等推进；
     * 3. 双向一致性断言：校验请求体入参单号与验签解出的 outTradeNo 严格一致，防止参数篡改伪造攻击；
     * 4. 验签成功后以官方保真单号加分布式锁，在临界区内推进订单状态：
     *    - 订单不存在抛出 ORDER_NOT_EXIST；
     *    - 订单已取消（延迟关单场景）：支付确认则发起退款，未确认则应答 failure 让渠道重试；
     *    - 订单未取消：支付确认则推进订单流转为 PAY 并触发出票；
     * 5. 统一释放分布式锁并返回渠道对账结果。
     * <p>
     * ALIPAY_NOTIFY_SUCCESS_RESULT = "success"（支付宝要求的明文返回）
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
        // 非法订单号在调 RPC / 加锁前校验，避免锁内抛非业务异常
        if (parseOrderNumber(rawOutTradeNo) == null) {
            log.error("支付宝回调订单号格式错误 outTradeNo : {}", rawOutTradeNo);
            return ALIPAY_NOTIFY_FAILURE_RESULT;
        }

        // 第一步：先验签与对账（Fail-Fast），验签通过前绝不占用分布式锁，绝不触碰订单分片库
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

        // 第二步：双向参数一致性断言（防止攻击者伪造入参单号与验签单号不一致）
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

        // 第三步：以验签保真的订单号加分布式锁，在临界区内安全推进订单状态
        RLock lock = serviceLockTool.getLock(LockType.Reentrant, UPDATE_ORDER_STATUS_LOCK,
                new String[]{verifiedOutTradeNo});
        if (!tryLockOrderLock(lock, verifiedOutTradeNo)) {
            // 拿不到锁就不处理：回调线程不能被无限占用，让支付宝按重试阶梯再来
            return ALIPAY_NOTIFY_FAILURE_RESULT;
        }
        try {
            Order order = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class).eq(Order::getOrderNumber, orderNumber));
            if (Objects.isNull(order)) {
                throw new TicketFlowFrameException(BaseCode.ORDER_NOT_EXIST);
            }
            if (Objects.equals(order.getOrderStatus(), OrderStatus.CANCEL.getCode())) {
                if (!ALIPAY_NOTIFY_SUCCESS_RESULT.equals(notifyVo.getPayResult())) {
                    log.error("支付宝回调对账未确认支付，暂不退款 orderNumber : {} payResult : {}",
                            orderNumber, notifyVo.getPayResult());
                    return ALIPAY_NOTIFY_FAILURE_RESULT;
                }
                // 退款失败返回 failure，让支付宝按重试周期继续回调，重试期间再次发起退款
                return orderRefundService.refundClosedOrder(verifiedOutTradeNo, order.getOrderPrice(),
                        PayChannel.ALIPAY.getValue())
                        ? ALIPAY_NOTIFY_SUCCESS_RESULT : ALIPAY_NOTIFY_FAILURE_RESULT;
            }

            if (ALIPAY_NOTIFY_SUCCESS_RESULT.equals(notifyVo.getPayResult())) {
                try {
                    orderService.updateOrderRelatedData(orderNumber, OrderStatus.PAY);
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
     * 支付回调获取订单锁的等待上限（秒）。
     * 锁内只有一次本地事务加少量远程调用，正常在毫秒级；超过这个时间说明另一条流程卡住了。
     */
    private static final long ORDER_LOCK_WAIT_SECONDS = 3L;

    /**
     * 订单列表分页默认/上限条数：防止单用户全量拉取与无上限 IN 查询。
     */
    private static final int ORDER_LIST_DEFAULT_PAGE_SIZE = 20;

    private static final int ORDER_LIST_MAX_PAGE_SIZE = 50;



    /**
     * 用带等待上限的方式拿订单锁。
     * <p>
     * 为什么不能 {@code lock.lock()} 无限等：支付回调的线程是<b>渠道的入账入口</b>，
     * 而锁内还会调支付服务（对账/退款），Redis 慢、或者交易对方卡住时，
     * 无限等待会把回调线程成片地挂在这里，进而拖垮整个服务的线程池——
     * 连普通查询和对账任务都会一起受害。
     * <p>
     * 拿不到锁就返回 false，让渠道按它自己的重试阶梯再来：
     * 渠道本来就有重试机制（我们也是靠它兜住“回调丢了”的情况），比我们死等划算。
     *
     * @return true = 已持有锁（调用方必须在 finally 里释放）；false = 没拿到，不要释放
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

    /**
     * 把渠道传来的单号解析成订单号，格式不合法返回 null。
     * <p>
     * 回调入口（支付宝）在调支付服务前、加锁前各校验一次：第一次挡住明显垃圾请求，
     * 第二次挡的是「验签回来的单号与入参不一致」的情况。两处都只关心「能不能解析」，
     * 所以统一在这里返回 null 而不是抛异常。
     */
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
     * 判断异常是否属于“订单状态已经被另一条流程改掉”——这是并发仲裁的正常结果，不是执行失败。
     * 条件更新没抢到（ORDER_STATUS_CHANGED），或者读到的状态已经不合法
     * （ORDER_CANCEL / ORDER_PAY / ORDER_REFUND）都归到这一类。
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
     * 支付回调里更新订单状态抛异常时的统一收尾。
     * <p>
     * 分两类：
     * <ul>
     *   <li>“状态已被另一条流程改掉”→ 按订单最新状态收尾（已取消就退款），应答成功；</li>
     *   <li>真正的执行失败（事务已回滚，订单根本没更新）→ 应答失败让渠道重试。
     *       这里不能应答成功：钱已经到账、订单却没动，告诉渠道“成功”等于把这笔支付永久丢掉。</li>
     * </ul>
     *
     * @return 对渠道应答的结果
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
     * 订单状态已经不在“未支付”时的收尾：按订单最新状态决定后续动作。
     * 渠道刚确认支付成功，所以这里不能只记一条日志——
     * 订单已被取消（延迟订单关闭）就必须退款，否则就是钱收了、票没给、也没人退。
     *
     * @return true = 已妥善处理（可对渠道应答成功）；false = 退款失败，需要渠道重试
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
        // 已被另一条支付回调置为已支付，或已退单：这笔支付已经处理过，不需要再动
        log.info("支付回调状态已被变更，订单当前状态 {} orderNumber : {}",
                latest.getOrderStatus(), orderNumber);
        return true;
    }



    // 支付/取消核心编排：
    // 事务内只处理 Order、OrderTicketUser、流水等本地 DB 写操作；
    // 事务提交后再执行 Redis、Lua、Feign 等非事务操作。
    @Transactional(rollbackFor = Exception.class)
    public void updateOrderRelatedData(Long orderNumber, OrderStatus orderStatus) {

        // 1. 只允许 PAY / CANCEL 两种状态变更。
        if (!(Objects.equals(orderStatus.getCode(), OrderStatus.CANCEL.getCode()) ||
                Objects.equals(orderStatus.getCode(), OrderStatus.PAY.getCode()))) {
            throw new TicketFlowFrameException(BaseCode.OPERATE_ORDER_STATUS_NOT_PERMIT);
        }

        // 2. 查询订单并校验当前状态是否合法，防止重复支付、重复取消。
        LambdaQueryWrapper<Order> orderLambdaQueryWrapper =
                Wrappers.lambdaQuery(Order.class).eq(Order::getOrderNumber, orderNumber);
        Order order = orderMapper.selectOne(orderLambdaQueryWrapper);
        checkOrderStatus(order);

        // 条件更新（CAS）的期望状态：本次迁移的前置状态必须仍然是它。
        // checkOrderStatus 已经把“当前不是未支付”的情况拦掉了，所以这里取到的就是本次迁移的期望值。
        Integer expectStatus = order.getOrderStatus();

        // 3. 查询订单下的票务用户记录，后续状态更新和流水记录都基于此数据。
        LambdaQueryWrapper<OrderTicketUser> orderTicketUserLambdaQueryWrapper =
                Wrappers.lambdaQuery(OrderTicketUser.class)
                        .eq(OrderTicketUser::getOrderNumber, order.getOrderNumber());
        List<OrderTicketUser> orderTicketUserList =
                orderTicketUserMapper.selectList(orderTicketUserLambdaQueryWrapper);

        if (CollectionUtil.isEmpty(orderTicketUserList)) {
            throw new TicketFlowFrameException(BaseCode.TICKET_USER_ORDER_NOT_EXIST);
        }

        // 4. 准备 Order 和 OrderTicketUser 的状态更新。
        Order updateOrder = new Order();
        updateOrder.setId(order.getId());
        updateOrder.setOrderStatus(orderStatus.getCode());

        OrderTicketUser updateOrderTicketUser = new OrderTicketUser();
        updateOrderTicketUser.setOrderStatus(orderStatus.getCode());

        Integer recordTypeCode = RecordType.CHANGE_STATUS.getCode();
        String recordTypeValue = RecordType.CHANGE_STATUS.getValue();

        if (Objects.equals(orderStatus.getCode(), OrderStatus.PAY.getCode())) {
            updateOrder.setPayOrderTime(DateUtils.now());
            updateOrderTicketUser.setPayOrderTime(DateUtils.now());
        } else if (Objects.equals(orderStatus.getCode(), OrderStatus.CANCEL.getCode())) {
            updateOrder.setCancelOrderTime(DateUtils.now());
            updateOrderTicketUser.setCancelOrderTime(DateUtils.now());

            // 取消订单意味着释放资源，因此流水类型记录为 INCREASE。
            recordTypeCode = RecordType.INCREASE.getCode();
            recordTypeValue = RecordType.INCREASE.getValue();
        }

        // 5. 事务内更新订单和订单票务状态。
        // 主订单用条件更新：把步骤 2 读到的状态写进 WHERE，让数据库承担最后一道裁决。
        // 分工：@ServiceLock 负责让同一订单的流程尽量不打架（降低竞争），
        // 这里的前置状态条件负责最终正确性——即使锁在故障切换的窗口里失效，
        // 两个状态迁移也不可能同时成功：影响行数为 1 的那个才是赢家。
        LambdaUpdateWrapper<Order> orderLambdaUpdateWrapper =
                Wrappers.lambdaUpdate(Order.class)
                        .eq(Order::getOrderNumber, order.getOrderNumber())
                        .eq(Order::getOrderStatus, expectStatus);
        int updateOrderResult = orderMapper.update(updateOrder, orderLambdaUpdateWrapper);

        LambdaUpdateWrapper<OrderTicketUser> orderTicketUserLambdaUpdateWrapper =
                Wrappers.lambdaUpdate(OrderTicketUser.class)
                        .eq(OrderTicketUser::getOrderNumber, order.getOrderNumber());
        int updateTicketUserOrderResult =
                orderTicketUserMapper.update(updateOrderTicketUser, orderTicketUserLambdaUpdateWrapper);

        // 主订单影响行数为 0：本次状态迁移没有抢到（状态已被另一条流程改掉），
        // 这是并发仲裁的正常结果，不是故障，用独立错误码让调用方按订单最新状态收尾。
        if (updateOrderResult <= 0) {
            throw new TicketFlowFrameException(BaseCode.ORDER_STATUS_CHANGED);
        }
        // 购票人订单更新失败：数据层面的异常，回滚整个本地事务。
        if (updateTicketUserOrderResult <= 0) {
            throw new TicketFlowFrameException(BaseCode.ORDER_CANCEL_ERROR);
        }
        if (Objects.equals(orderStatus.getCode(), OrderStatus.PAY.getCode())) {
            // 支付成功率 = PAY_SUCCESS / 受理量：只统计真正把订单推进到已支付的成功回调
            BusinessMetrics.increment(meterRegistry, Metrics.PAY_SUCCESS_TOTAL);
        }

        // 6. 构建状态变更流水，同时记录订单对应的座位信息。
        List<SeatIdAndTicketUserIdDomain> seatIdAndTicketUserIdDomainList = new ArrayList<>();
        List<OrderTicketUserRecord> orderTicketUserRecordList = new ArrayList<>();

        for (OrderTicketUser orderTicketUser : orderTicketUserList) {
            OrderTicketUserRecord orderTicketUserRecord = new OrderTicketUserRecord();
            BeanUtil.copyProperties(orderTicketUser, orderTicketUserRecord);
            orderTicketUserRecord.setId(uidGenerator.getUid());
            orderTicketUserRecord.setIdentifierId(order.getIdentifierId());
            orderTicketUserRecord.setTicketUserOrderId(orderTicketUser.getId());
            orderTicketUserRecord.setRecordTypeCode(recordTypeCode);
            orderTicketUserRecord.setRecordTypeValue(recordTypeValue);

            orderTicketUserRecordList.add(orderTicketUserRecord);

            seatIdAndTicketUserIdDomainList.add(
                    new SeatIdAndTicketUserIdDomain(
                            orderTicketUser.getSeatId(),
                            orderTicketUser.getTicketUserId()));
        }

        // 流水与订单状态放在同一个本地事务中，保证状态变化和操作记录一致。
        orderTicketUserRecordService.saveBatch(orderTicketUserRecordList);

        // 7. 提前整理节目维度的座位数据，供事务提交后的缓存/库存操作使用。
        Long programId = order.getProgramId();

        Map<Long, List<OrderTicketUser>> orderTicketUserSeatList =
                orderTicketUserList.stream()
                        .collect(Collectors.groupingBy(OrderTicketUser::getTicketCategoryId));

        Map<Long, List<Long>> seatMap = new HashMap<>(orderTicketUserSeatList.size());
        orderTicketUserSeatList.forEach((k, v) -> {
            seatMap.put(k,
                    v.stream()
                            .map(OrderTicketUser::getSeatId)
                            .collect(Collectors.toList()));
        });

        // 8. 登记节目数据同步（V2）：DB 是 Redis 的派生态，状态改了就必须保证有人把 DB 推到目标状态。
        // 登记与状态 CAS 在同一个本地事务里，所以"状态改成功"与"留下待同步记录"要么同时成立，要么都不成立；
        // 真正的 Feign 调用放在事务提交后（见步骤 9），避免把外部调用塞进事务、拖住行锁。
        // payload 只由本事务已经写下的数据构造，不读 Redis：Redis 故障不得回滚已提交的订单状态。
        final ProgramSyncPayload programSyncPayload;
        // V1 也走 outbox：延迟消息只有一次投递机会，失败只留日志，DB 会永久停在旧状态。
        // outbox 与订单状态同事务登记，失败可重试，V1/V2 用同一套收敛语义。
        boolean syncProgramData = Objects.equals(orderStatus.getCode(), OrderStatus.PAY.getCode())
                || Objects.equals(orderStatus.getCode(), OrderStatus.CANCEL.getCode());
        if (syncProgramData) {
            programSyncPayload = ProgramSyncPayload.of(
                    programId,
                    order.getOrderNumber(),
                    order.getIdentifierId(),
                    Objects.equals(orderStatus.getCode(), OrderStatus.PAY.getCode())
                            ? SellStatus.SOLD.getCode() : SellStatus.NO_SOLD.getCode(),
                    order.getOrderVersion(),
                    seatMap);
            orderProgramSyncMapper.enqueue(
                    order.getOrderNumber(), DateUtils.now(), JSON.toJSONString(programSyncPayload));
        } else {
            programSyncPayload = null;
        }

        // 9. 事务提交后执行 Redis / Lua / Feign 等操作。
        // 订单状态已经提交，后续操作失败不再回滚订单事务，由对账任务与节目数据同步重试任务最终修复。
        Runnable afterCommitWork = () -> {
            try {

                // 取消订单时安全回减用户维度的限购数量统计（防负数，保留剩余TTL）。
                if (Objects.equals(orderStatus.getCode(), OrderStatus.CANCEL.getCode())) {
                    orderProgramCacheReverseService.safeRollbackAccountOrderCount(
                            order.getUserId(), order.getProgramId(), updateTicketUserOrderResult);
                }

                // 根据版本执行对应的座位、库存及节目数据更新。
                // V1：Lua + 延迟消息收敛 DB（延迟链路没有闭环校验，属已知边界）；
                // V2：Lua 收敛 Redis，随后由 outbox 推动 DB 收敛。
                orderProgramCacheReverseService.syncProgramCache(
                        programId,
                        seatMap,
                        orderStatus,
                        order.getIdentifierId(),
                        order.getUserId(),
                        seatIdAndTicketUserIdDomainList,
                        order.getOrderVersion());

                // 事务已提交、Redis 已收敛，现在推进派生数据；
                // 失败只会留下一行待重试记录，不会影响已完成的支付/取消。
                if (Objects.nonNull(programSyncPayload)) {
                    orderProgramSyncService.flushAfterCommit(programSyncPayload);
                }

                // 支付成功即出票：失败只记日志，不影响已完成的支付；缺票可由票据查询/补偿任务重建
                if (Objects.equals(orderStatus.getCode(), OrderStatus.PAY.getCode())) {
                    try {
                        ticketService.issueForPaidOrder(order, orderTicketUserList);
                    } catch (Exception e) {
                        log.error("支付成功后出票失败 orderNumber : {}", orderNumber, e);
                    }
                }

            } catch (Exception e) {
                // afterCommit 失败不能再回滚已提交事务，交由后续对账任务与重试任务兜底。
                log.error("支付/取消后数据同步失败 订单号 : {} 状态 : {}",
                        orderNumber, orderStatus, e);
            }
        };

        // 10. 正常事务场景下注册 afterCommit，确保只有 DB 事务提交成功后才执行后续同步。
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    afterCommitWork.run();
                }
            });
        } else {
            // 无事务上下文时直接执行，兼容自调用、单元测试等场景。
            afterCommitWork.run();
        }
    }

    public void checkOrderStatus(Order order) {
        if (Objects.isNull(order)) {
            throw new TicketFlowFrameException(BaseCode.ORDER_NOT_EXIST);
        }
        if (Objects.equals(order.getOrderStatus(), OrderStatus.CANCEL.getCode())) {
            throw new TicketFlowFrameException(BaseCode.ORDER_CANCEL);
        }
        if (Objects.equals(order.getOrderStatus(), OrderStatus.PAY.getCode())) {
            throw new TicketFlowFrameException(BaseCode.ORDER_PAY);
        }
        if (Objects.equals(order.getOrderStatus(), OrderStatus.REFUND.getCode())) {
            throw new TicketFlowFrameException(BaseCode.ORDER_REFUND);
        }
    }

    /**
     * 解析当前请求的登录用户 id。
     * <p>
     * 网关校验 token 之后会把 user_id 写进请求头，下游由 BaseParameterHolder 取出；这里的优先级是
     * 「上下文身份 > 参数里的 userId」。上下文存在时忽略参数，避免请求体伪造 userId 造成水平越权；
     * 上下文不存在时（服务间内部调用）才回退到参数值。
     */
    private Long resolveCurrentUserId(final Long fallbackUserId) {
        return RequestIdentity.resolveUserId(fallbackUserId, BaseCode.USER_ID_AND_ORDER_NUMBER_NOT_EXIST);
    }

    /**
     * 订单归属校验：订单详情会带出购票人信息，必须确认订单属于当前登录用户。
     * 跨用户访问统一按「订单不存在」返回，避免把「单号存在但不属于你」这一信息泄露出去。
     */
    private void assertOrderOwnership(final Order order) {
        String currentUserId = BaseParameterHolder.getParameter(Constant.USER_ID);
        if (StringUtil.isNotEmpty(currentUserId) && !String.valueOf(order.getUserId()).equals(currentUserId)) {
            log.warn("订单归属校验失败, orderNumber={}, currentUserId={}", order.getOrderNumber(), currentUserId);
            throw new TicketFlowFrameException(BaseCode.ORDER_NOT_EXIST);
        }
    }

    public List<OrderListVo> selectList(OrderListDto orderListDto) {
        List<OrderListVo> orderListVos = new ArrayList<>();
        // 以网关/网关之外注入的身份为准：DTO 里的 userId 来自请求体，可被任意篡改，
        // 直接用它会变成「传别人的 userId 就能查别人的订单」的水平越权。
        Long queryUserId = resolveCurrentUserId(orderListDto.getUserId());
        // 强制分页：避免单用户全量订单 + 无上限 IN 查询（大包传输/内存暴涨/跨分片阻塞）
        int page = Objects.isNull(orderListDto.getPage()) || orderListDto.getPage() < 1 ? 1 : orderListDto.getPage();
        int size = Objects.isNull(orderListDto.getSize()) || orderListDto.getSize() < 1
                ? ORDER_LIST_DEFAULT_PAGE_SIZE : Math.min(orderListDto.getSize(), ORDER_LIST_MAX_PAGE_SIZE);
        long offset = (long) (page - 1) * size;
        LambdaQueryWrapper<Order> orderLambdaQueryWrapper =
                Wrappers.lambdaQuery(Order.class)
                        .eq(Order::getUserId, queryUserId)
                        .orderByDesc(Order::getCreateOrderTime)
                        .last("limit " + offset + "," + size);
        List<Order> orderList = orderMapper.selectList(orderLambdaQueryWrapper);
        if (CollectionUtil.isEmpty(orderList)) {
            return orderListVos;
        }
        orderListVos = BeanUtil.copyToList(orderList, OrderListVo.class);
        List<OrderTicketUserAggregate> orderTicketUserAggregateList =
                orderTicketUserMapper.selectOrderTicketUserAggregate(orderList.stream().map(Order::getOrderNumber).
                        collect(Collectors.toList()));
        Map<Long, Integer> orderTicketUserAggregateMap = orderTicketUserAggregateList.stream()
                .collect(Collectors.toMap(OrderTicketUserAggregate::getOrderNumber,
                        OrderTicketUserAggregate::getOrderTicketUserCount, (v1, v2) -> v2));
        for (OrderListVo orderListVo : orderListVos) {
            orderListVo.setTicketCount(orderTicketUserAggregateMap.get(orderListVo.getOrderNumber()));
        }
        return orderListVos;
    }

    public OrderGetVo get(OrderGetDto orderGetDto) {
        LambdaQueryWrapper<Order> orderLambdaQueryWrapper =
                Wrappers.lambdaQuery(Order.class).eq(Order::getOrderNumber, orderGetDto.getOrderNumber());
        Order order = orderMapper.selectOne(orderLambdaQueryWrapper);
        if (Objects.isNull(order)) {
            throw new TicketFlowFrameException(BaseCode.ORDER_NOT_EXIST);
        }
        assertOrderOwnership(order);
        LambdaQueryWrapper<OrderTicketUser> orderTicketUserLambdaQueryWrapper =
                Wrappers.lambdaQuery(OrderTicketUser.class).eq(OrderTicketUser::getOrderNumber, order.getOrderNumber());
        List<OrderTicketUser> orderTicketUserList = orderTicketUserMapper.selectList(orderTicketUserLambdaQueryWrapper);
        if (CollectionUtil.isEmpty(orderTicketUserList)) {
            throw new TicketFlowFrameException(BaseCode.TICKET_USER_ORDER_NOT_EXIST);
        }

        OrderGetVo orderGetVo = new OrderGetVo();
        BeanUtil.copyProperties(order, orderGetVo);

        List<OrderTicketInfoVo> orderTicketInfoVoList = new ArrayList<>();
        Map<BigDecimal, List<OrderTicketUser>> orderTicketUserMap =
                orderTicketUserList.stream().collect(Collectors.groupingBy(OrderTicketUser::getOrderPrice));
        orderTicketUserMap.forEach((k, v) -> {
            OrderTicketInfoVo orderTicketInfoVo = new OrderTicketInfoVo();
            String seatInfo = v.stream()
                    .map(OrderTicketUser::getSeatInfo)
                    .filter(StringUtil::isNotEmpty)
                    .collect(Collectors.joining(","));
            if (StringUtil.isEmpty(seatInfo)) {
                seatInfo = "暂无座位信息";
            }
            orderTicketInfoVo.setSeatInfo(seatInfo);
            orderTicketInfoVo.setPrice(v.get(0).getOrderPrice());
            orderTicketInfoVo.setQuantity(v.size());
            orderTicketInfoVo.setRelPrice(v.stream().map(OrderTicketUser::getOrderPrice)
                    .reduce(BigDecimal.ZERO, BigDecimal::add));
            orderTicketInfoVoList.add(orderTicketInfoVo);
        });

        orderGetVo.setOrderTicketInfoVoList(orderTicketInfoVoList);

        UserGetAndTicketUserListDto userGetAndTicketUserListDto = new UserGetAndTicketUserListDto();
        userGetAndTicketUserListDto.setUserId(order.getUserId());
        ApiResponse<UserGetAndTicketUserListVo> userGetAndTicketUserApiResponse =
                userClient.getUserAndTicketUserList(userGetAndTicketUserListDto);

        if (!Objects.equals(userGetAndTicketUserApiResponse.getCode(), BaseCode.SUCCESS.getCode())) {
            throw new TicketFlowFrameException(userGetAndTicketUserApiResponse);

        }
        UserGetAndTicketUserListVo userAndTicketUserListVo =
                Optional.ofNullable(userGetAndTicketUserApiResponse.getData())
                        .orElseThrow(() -> new TicketFlowFrameException(BaseCode.RPC_RESULT_DATA_EMPTY));
        if (Objects.isNull(userAndTicketUserListVo.getUserVo())) {
            throw new TicketFlowFrameException(BaseCode.USER_EMPTY);
        }
        if (CollectionUtil.isEmpty(userAndTicketUserListVo.getTicketUserVoList())) {
            throw new TicketFlowFrameException(BaseCode.TICKET_USER_EMPTY);
        }
        Map<Long, TicketUserVo> ticketUserVoMap = userAndTicketUserListVo.getTicketUserVoList()
                .stream().collect(Collectors.toMap(TicketUserVo::getId, ticketUserVo -> ticketUserVo, (v1, v2) -> v2));
        List<TicketUserVo> filterTicketUserVoList = orderTicketUserList.stream()
                // 购票人可能已被删除导致缺失，过滤空条目避免下游生成全空对象
                .map(orderTicketUser -> ticketUserVoMap.get(orderTicketUser.getTicketUserId()))
                .filter(Objects::nonNull)
                .toList();
        UserInfoVo userInfoVo = new UserInfoVo();
        BeanUtil.copyProperties(userAndTicketUserListVo.getUserVo(), userInfoVo);
        UserAndTicketUserInfoVo userAndTicketUserInfoVo = new UserAndTicketUserInfoVo();
        userAndTicketUserInfoVo.setUserInfoVo(userInfoVo);
        userAndTicketUserInfoVo.setTicketUserInfoVoList(BeanUtil.copyToList(filterTicketUserVoList, TicketUserInfoVo.class));
        orderGetVo.setUserAndTicketUserInfoVo(userAndTicketUserInfoVo);

        return orderGetVo;
    }

    /**
     * 查询某用户在某节目下的订单数。
     * <p>
     * 归属口径与 selectList/get 一致：网关注入的登录身份优先，只有拿不到登录态时（program-service
     * 通过 OrderClient 的内部调用）才回退到请求体 userId。否则匿名请求只要换个 userId 就能读出
     * 别人买了几张票。
     */
    public AccountOrderCountVo accountOrderCount(AccountOrderCountDto accountOrderCountDto) {
        Long queryUserId = resolveCurrentUserId(accountOrderCountDto.getUserId());
        AccountOrderCountVo accountOrderCountVo = new AccountOrderCountVo();
        accountOrderCountVo.setCount(orderMapper.accountOrderCount(queryUserId,
                accountOrderCountDto.getProgramId()));
        return accountOrderCountVo;
    }


    // V2 Kafka 消费者入口：先 Feign 锁定 program 侧的座位+库存，再在本事务建 DB 订单
    // 幂等：durationTime=0 不写幂等标记（省 2 次 GET + 1 次 SET，RTT 5→2），
    // 重复消息由 doCreate 的 selectOne 防重 + DB 唯一索引 d_order_order_number_IDX + ORDER_EXIST 幂等特判兜底。
    //
    // 事务边界：Feign 扣 DB 是网络 IO，刻意放在本地事务之外执行，避免远程调用期间占用 Hikari 连接；
    // 只有订单落库段（createByMq）用 TransactionTemplate 圈事务，失败时事务回滚再走反向恢复。
    @RepeatExecuteLimit(name = CREATE_PROGRAM_ORDER_MQ, keys = {"#orderCreateMq.orderNumber"}, durationTime = 0)
    public String createMq(OrderCreateMq orderCreateMq) {
        // 幂等前置校验：Kafka 至少一次投递、对账重放都可能重复投递同一订单号。
        // 必须先查本地订单再执行远程扣减：否则重复消息会再次调用 program 侧锁定（座位已 LOCK → 40011），
        // 既白白触发重试，又可能把已成功建单的消息误记为 DISCARD_ORDER。
        Order existingOrder = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class)
                .eq(Order::getOrderNumber, orderCreateMq.getOrderNumber()));
        if (Objects.nonNull(existingOrder)) {
            log.info("重复建单消息 幂等成功 订单号 : {}", orderCreateMq.getOrderNumber());
            return String.valueOf(existingOrder.getOrderNumber());
        }
        List<OrderTicketUserCreateDto> orderTicketUserCreateDtoList = orderCreateMq.getOrderTicketUserCreateDtoList();
        String orderNumber;
        try {
            //使用 Stream API 按 ticketCategoryId 分组并计数
            Map<Long, Long> countMap = orderTicketUserCreateDtoList.stream()
                    .collect(Collectors.groupingBy(OrderTicketUserCreateDto::getTicketCategoryId, Collectors.counting()));
            //将统计结果转换为列表，存入 TicketCountDto 对象中
            List<TicketCategoryCountDto> ticketCountList = countMap.entrySet().stream()
                    .map(entry -> new TicketCategoryCountDto(entry.getKey(), entry.getValue()))
                    .toList();
            //修改节目服务中的座位状态和扣减库存（事务外：网络 IO 不占本地 DB 连接）
            ReduceRemainNumberDto reduceRemainNumberDto = new ReduceRemainNumberDto();
            reduceRemainNumberDto.setOrderNumber(orderCreateMq.getOrderNumber());
            reduceRemainNumberDto.setProgramId(orderCreateMq.getProgramId());
            reduceRemainNumberDto.setSellStatus(SellStatus.LOCK.getCode());
            reduceRemainNumberDto.setSeatIdList(orderTicketUserCreateDtoList.stream().map(OrderTicketUserCreateDto::getSeatId).collect(Collectors.toList()));
            reduceRemainNumberDto.setTicketCategoryCountDtoList(ticketCountList);
            ApiResponse<Boolean> programApiResponse = programClient.operateSeatLockAndTicketCategoryRemainNumber(reduceRemainNumberDto);
            if (!Objects.equals(programApiResponse.getCode(), BaseCode.SUCCESS.getCode())) {
                //丢弃记录统一由 CreateOrderConsumer 外层 catch 写入，此处不再重复写入
                throw new TicketFlowFrameException(programApiResponse);
            }
            try {
                //真正地创建订单（独立事务）
                orderNumber = createOrderInTransaction(orderCreateMq);
            } catch (Exception e) {
                //Feign 已扣减 DB（座位 LOCK + 余票扣减）但本地建单失败（事务回滚，订单不存在）：
                //远程扣减不受本地事务回滚影响，需显式反向恢复 DB（内部对"订单已存在"自动跳过）
                rollbackProgramDataByCreateFail(orderCreateMq, reduceRemainNumberDto);
                throw e;
            }
        } catch (TicketFlowFrameException e) {
            // 重复消息（Kafka 重投/对账重放）：订单已存在视为幂等成功，不抛异常、不写 DISCARD_ORDER
            if (Objects.equals(e.getCode(), BaseCode.ORDER_EXIST.getCode())) {
                Order existOrder = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class)
                        .eq(Order::getOrderNumber, orderCreateMq.getOrderNumber()));
                if (Objects.nonNull(existOrder)) {
                    log.info("重复建单消息 幂等成功 订单号 : {}", orderCreateMq.getOrderNumber());
                    return String.valueOf(existOrder.getOrderNumber());
                }
            }
            // 只有确定性业务码才转成不可重试异常；40039/70005 这类瞬时失败继续走退避重试。
            throw classifyCreateException(e);
        }
        // 建单完成标记：供前端 /order/get/cache 轮询终态，同时支撑 PENDING 对账的"已建单"判定。
        // TTL 10min > 对账 3min 滞后窗口（ReconciliationTask 按 3min 前的 ProgramRecordTask 触发），
        // 确保对账首次裁决该 PENDING 条目时标记尚未过期。放在事务提交之后写，避免回滚也留标记。
        redisCache.set(RedisKeyBuild.createRedisKey(RedisKeyManage.ORDER_MQ, orderNumber), orderNumber, 10, TimeUnit.MINUTES);
        return orderNumber;
    }

    /**
     * 建单异常分类：确定性业务失败 → {@link NonRetryableOrderException}（错误处理器直接留痕），
     * 其余保持原类型（错误处理器退避重试）。
     */
    private RuntimeException classifyCreateException(TicketFlowFrameException e) {
        if (Objects.nonNull(e.getCode()) && NON_RETRYABLE_ORDER_CODES.contains(e.getCode())) {
            return new NonRetryableOrderException(e.getCode(), e.getMessage(), e);
        }
        return e;
    }

    /**
     * 在独立事务中完成订单落库（createByMq）。
     * 用 TransactionTemplate 显式圈事务，使调用方可以在事务外先做 Feign 网络调用。
     */
    private String createOrderInTransaction(OrderCreateMq orderCreateMq) {
        return transactionTemplate.execute(status -> createByMq(orderCreateMq));
    }

    /**
     * 建单失败后的 DB 反向恢复。
     * 反向恢复是补偿式操作，失败仅记日志不掩盖原建单异常，
     * 残留漂移由 DISCARD_ORDER 记录观测兜底。
     */
    private void rollbackProgramDataByCreateFail(OrderCreateMq orderCreateMq, ReduceRemainNumberDto reduceRemainNumberDto) {
        try {
            // 订单已存在（消息重放等）不执行反向恢复，避免释放已建订单的座位
            Long orderCount = orderMapper.selectCount(Wrappers.lambdaQuery(Order.class)
                    .eq(Order::getOrderNumber, orderCreateMq.getOrderNumber()));
            if (orderCount > 0) {
                log.info("建单失败反向恢复跳过 订单已存在 订单号 : {}", orderCreateMq.getOrderNumber());
                return;
            }
            ProgramOperateDataDto programOperateDataDto = new ProgramOperateDataDto();
            programOperateDataDto.setProgramId(orderCreateMq.getProgramId());
            programOperateDataDto.setSeatIdList(reduceRemainNumberDto.getSeatIdList());
            programOperateDataDto.setTicketCategoryCountDtoList(reduceRemainNumberDto.getTicketCategoryCountDtoList());
            programOperateDataDto.setSellStatus(SellStatus.NO_SOLD.getCode());
            programOperateDataDto.setOrderVersion(orderCreateMq.getOrderVersion());
            programOperateDataDto.setOrderNumber(orderCreateMq.getOrderNumber());
            ApiResponse<Boolean> programApiResponse = programClient.operateProgramData(programOperateDataDto);
            if (!Objects.equals(programApiResponse.getCode(), BaseCode.SUCCESS.getCode())) {
                log.error("建单失败反向恢复DB失败 订单号 : {} 响应 : {}", orderCreateMq.getOrderNumber(), JSON.toJSONString(programApiResponse));
            }
            // 清理 DB 锁定凭据
            RedisKeyBuild lockRecordKey = RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_ORDER_LOCK_RECORD,
                    orderCreateMq.getProgramId(),
                    orderCreateMq.getOrderNumber());
            redisCache.del(lockRecordKey);
        } catch (Exception e) {
            log.error("建单失败反向恢复DB异常 订单号 : {}", orderCreateMq.getOrderNumber(), e);
        }
    }

    public String getCache(OrderGetDto orderGetDto) {
        return redisCache.get(RedisKeyBuild.createRedisKey(RedisKeyManage.ORDER_MQ, orderGetDto.getOrderNumber()), String.class);
    }

    /**
     * 丢弃订单（消息延迟超时被 CreateOrderConsumer 丢弃）的 Redis 座位回滚。
     * 逻辑在 {@link OrderProgramCacheReverseService}，这里保留入口是为了让 OrderTaskService 与
     * CreateOrderConsumer 继续只依赖订单服务，不必知道座位缓存怎么回滚。
     */
    public void rollbackProgramSeatByDiscard(OrderCreateMq orderCreateMq) {
        orderProgramCacheReverseService.rollbackProgramSeatByDiscard(orderCreateMq);
    }

    @RepeatExecuteLimit(name = CANCEL_PROGRAM_ORDER, keys = {"#orderCancelDto.orderNumber"})
    @ServiceLock(name = UPDATE_ORDER_STATUS_LOCK, keys = {"#orderCancelDto.orderNumber"})
    @Transactional(rollbackFor = Exception.class)
    public boolean initiateCancel(OrderCancelDto orderCancelDto) {
        Order order = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class)
                .eq(Order::getOrderNumber, orderCancelDto.getOrderNumber()));
        if (Objects.isNull(order)) {
            throw new TicketFlowFrameException(BaseCode.ORDER_NOT_EXIST);
        }
        // 归属校验放在这里而不是 cancel() 里：cancel() 还有两个内部调用方
        // （UnpaidOrderCancelTask 超时关单、DelayOrderCancelConsumer 延迟关单），
        // 它们没有登录身份，加了校验会把自动关单一起挡掉。
        // 本方法是唯一的 HTTP 取消入口，校验落在这里刚好覆盖「拿别人单号取消别人订单」。
        assertOrderOwnership(order);
        if (!Objects.equals(order.getOrderStatus(), OrderStatus.NO_PAY.getCode())) {
            throw new TicketFlowFrameException(BaseCode.CAN_NOT_CANCEL);
        }
        return cancel(orderCancelDto);
    }
}
