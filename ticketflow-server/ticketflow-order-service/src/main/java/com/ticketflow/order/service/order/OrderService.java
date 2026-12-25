package com.ticketflow.order.service.order;

import com.ticketflow.order.service.payment.OrderPaymentService;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.ticketflow.contract.domain.OrderCreateMq;
import com.ticketflow.contract.dto.AccountOrderCountDto;
import com.ticketflow.order.dto.OrderCancelDto;
import com.ticketflow.contract.dto.OrderCreateCommand;
import com.ticketflow.order.dto.OrderGetDto;
import com.ticketflow.order.dto.OrderListDto;
import com.ticketflow.order.dto.OrderPayCheckDto;
import com.ticketflow.order.dto.OrderPayDto;
import com.ticketflow.order.entity.Order;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.contract.vo.AccountOrderCountVo;
import com.ticketflow.order.vo.OrderGetVo;
import com.ticketflow.order.vo.OrderListVo;
import com.ticketflow.order.vo.OrderPayCheckVo;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

import static com.ticketflow.core.RedisKeyManage.ORDER_MQ;

/**
 * 订单模块对外 Facade。
 * <p>
 * 查询、建单、支付、生命周期分别由独立 Bean 承担；本类只保留稳定入口，避免控制器、
 * Kafka 消费者和延时任务依赖多个内部服务。锁、事务和状态机约束由各内部服务保证。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderService extends ServiceImpl<OrderMapper, Order> {

    private final OrderQueryService orderQueryService;
    private final OrderCreateService orderCreateService;
    private final OrderPaymentService orderPaymentService;
    private final OrderLifecycleService orderLifecycleService;
    private final OrderProgramCacheReverseService orderProgramCacheReverseService;
    private final RedisCache redisCache;

    public String createByMq(OrderCreateMq orderCreateMq) {
        return orderCreateService.createByMq(orderCreateMq);
    }

    public String doCreate(OrderCreateCommand orderCreateDomain) {
        return orderCreateService.doCreate(orderCreateDomain);
    }

    public String createMq(OrderCreateMq orderCreateMq) {
        return orderCreateService.createMq(orderCreateMq);
    }

    public boolean cancel(OrderCancelDto orderCancelDto) {
        return orderLifecycleService.cancel(orderCancelDto);
    }

    public boolean initiateCancel(OrderCancelDto orderCancelDto) {
        return orderLifecycleService.initiateCancel(orderCancelDto);
    }

    public void updateOrderRelatedData(Long orderNumber, OrderStatus orderStatus) {
        orderLifecycleService.updateOrderRelatedData(orderNumber, orderStatus);
    }

    public void checkOrderStatus(Order order) {
        orderLifecycleService.checkOrderStatus(order);
    }

    public String pay(OrderPayDto orderPayDto) {
        return orderPaymentService.pay(orderPayDto);
    }

    public OrderPayCheckVo payCheck(OrderPayCheckDto orderPayCheckDto) {
        return orderPaymentService.payCheck(orderPayCheckDto);
    }

    /**
     * 内部支付补偿入口：渠道已收款但订单未收敛时使用，不依赖前端轮询。
     */
    public boolean convergePaidOrder(Long orderNumber) {
        return orderPaymentService.convergePaidOrder(orderNumber);
    }

    public String alipayNotify(HttpServletRequest request) {
        return orderPaymentService.alipayNotify(request);
    }

    public List<OrderListVo> selectList(OrderListDto orderListDto) {
        return orderQueryService.selectList(orderListDto);
    }

    public OrderGetVo get(OrderGetDto orderGetDto) {
        return orderQueryService.get(orderGetDto);
    }

    public AccountOrderCountVo accountOrderCount(AccountOrderCountDto accountOrderCountDto) {
        return orderQueryService.accountOrderCount(accountOrderCountDto);
    }

    /**
     * 订单存在性查询（内部接口）。孤儿锁座回收用它判断「Lua 已扣减但可能没建成订单」的单。
     */
    public Boolean exists(com.ticketflow.contract.dto.OrderExistsDto orderExistsDto) {
        return orderQueryService.exists(orderExistsDto);
    }

    public String getCache(OrderGetDto orderGetDto) {
        return redisCache.get(RedisKeyBuild.createRedisKey(
                ORDER_MQ, orderGetDto.getOrderNumber()), String.class);
    }

    /**
     * 丢弃订单的 Redis/DB 座位回滚入口，具体语义由缓存逆服务负责。
     */
    public boolean rollbackProgramSeatByDiscard(OrderCreateMq orderCreateMq) {
        return orderProgramCacheReverseService.tryRollbackProgramSeatByDiscard(orderCreateMq, true);
    }

    public boolean tryRollbackProgramSeatByDiscard(OrderCreateMq orderCreateMq, boolean allowDbRelease) {
        return orderProgramCacheReverseService.tryRollbackProgramSeatByDiscard(orderCreateMq, allowDbRelease);
    }

    public void removePendingOrder(OrderCreateMq orderCreateMq) {
        orderLifecycleService.removePendingOrder(orderCreateMq);
    }
}
