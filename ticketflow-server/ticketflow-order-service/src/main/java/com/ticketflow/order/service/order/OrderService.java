package com.ticketflow.order.service.order;

import com.ticketflow.order.service.payment.PaymentService;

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

import static com.ticketflow.constant.RedisKeyManage.ORDER_MQ;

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
    private final PaymentService paymentService;
    private final OrderLifecycleService orderLifecycleService;
    private final ProgramCacheReverseService programCacheReverseService;
    private final RedisCache redisCache;

    /**
     * 事务内建单：写入主订单、购票人明细、购票人流水与订单节目关联。
     * <p>
     * 订单号已存在时抛 {@code ORDER_EXIST}，不做覆盖。
     *
     * @param orderCreateMq Kafka 建单消息
     * @return 订单号字符串
     */
    public String createByMq(OrderCreateMq orderCreateMq) {
        return orderCreateService.createByMq(orderCreateMq);
    }

    /**
     * 事务内建单（命令对象版本）：写入主订单、购票人明细、流水与订单节目关联。
     * <p>
     * 订单号已存在时抛 {@code ORDER_EXIST}。
     *
     * @param orderCreateDomain 建单命令（Feign 同步与 Kafka 异步共用）
     * @return 订单号字符串
     */
    public String doCreate(OrderCreateCommand orderCreateDomain) {
        return orderCreateService.doCreate(orderCreateDomain);
    }

    /**
     * V2 Kafka 建单入口：幂等前置检查 → 远程锁座扣余票（事务外）→ 本地事务建单 → 写完成标记。
     * <p>
     * 重复消息按订单号幂等返回已有订单；本地建单失败会反向恢复 program 侧锁座数据。
     * 确定性业务失败包装为 {@code NonRetryableOrderException}，其余异常原样抛出供消费端重试。
     *
     * @param orderCreateMq Kafka 建单消息
     * @return 订单号字符串
     */
    public String createMq(OrderCreateMq orderCreateMq) {
        return orderCreateService.createMq(orderCreateMq);
    }

    /**
     * 内部取消入口（带重复执行限制与订单状态锁）：把未支付订单迁移为已取消。
     * <p>
     * 不做归属校验，供定时关单等无登录态的内部流程调用；状态迁移由状态机与 CAS 兜底。
     *
     * @param orderCancelDto 取消参数，orderNumber 必填
     * @return 固定返回 true
     */
    public boolean cancel(OrderCancelDto orderCancelDto) {
        return orderLifecycleService.cancel(orderCancelDto);
    }

    /**
     * HTTP 取消入口：校验订单存在、归属当前用户且仍为未支付，再执行取消。
     *
     * @param orderCancelDto 取消参数，orderNumber 必填
     * @return true 表示取消成功
     * @throws com.ticketflow.exception.TicketFlowFrameException 订单不存在（越权同样返回该码）、非未支付状态
     */
    public boolean initiateCancel(OrderCancelDto orderCancelDto) {
        return orderLifecycleService.initiateCancel(orderCancelDto);
    }

    /**
     * 状态迁移（仅允许 PAY / CANCEL）：状态机校验 + 条件 CAS 更新主订单与购票人，
     * 同事务写流水与节目同步 outbox，事务提交后收敛 Redis 并异步推送/出票。
     *
     * @param orderNumber 订单号
     * @param orderStatus 目标状态，仅支持 PAY 与 CANCEL
     * @throws com.ticketflow.exception.TicketFlowFrameException 目标状态非法或当前状态不允许迁移
     */
    public void updateOrderRelatedData(Long orderNumber, OrderStatus orderStatus) {
        orderLifecycleService.updateOrderRelatedData(orderNumber, orderStatus);
    }

    /**
     * 校验订单存在且处于可操作状态：已取消、已支付、已退单、退款中均抛对应业务码。
     *
     * @param order 待校验订单，可为 null（抛订单不存在）
     */
    public void checkOrderStatus(Order order) {
        orderLifecycleService.checkOrderStatus(order);
    }

    /**
     * 发起支付：锁内校验订单并记录支付渠道，锁外调用渠道；返回渠道支付表单/链接。
     *
     * @param orderPayDto 支付参数（订单号、渠道等）
     * @return 渠道返回的支付表单或链接
     */
    public String pay(OrderPayDto orderPayDto) {
        return paymentService.pay(orderPayDto);
    }

    /**
     * 支付结果查询：锁外查渠道，必要时锁内重读订单并做状态机迁移与条件更新。
     *
     * @param orderPayCheckDto 查询参数（订单号）
     * @return 订单状态与支付结果
     */
    public OrderPayCheckVo payCheck(OrderPayCheckDto orderPayCheckDto) {
        return paymentService.payCheck(orderPayCheckDto);
    }

    /**
     * 内部支付补偿入口：渠道已收款但订单未收敛时使用，不依赖前端轮询。
     */
    public boolean convergePaidOrder(Long orderNumber) {
        return paymentService.convergePaidOrder(orderNumber);
    }

    /**
     * 支付宝异步通知：验签 → 锁订单 → 本地状态迁移或已取消订单自动退款。
     *
     * @param request 支付宝回调请求
     * @return 返回给支付宝的应答字符串
     */
    public String alipayNotify(HttpServletRequest request) {
        return paymentService.alipayNotify(request);
    }

    /**
     * 当前用户的订单分页列表：按创建时间倒序，默认每页 20、上限 50，并补齐每单购票人数量。
     *
     * @param orderListDto 分页与用户参数（用户以网关身份为准）
     * @return 订单列表
     */
    public List<OrderListVo> selectList(OrderListDto orderListDto) {
        return orderQueryService.selectList(orderListDto);
    }

    /**
     * 订单详情：归属校验后聚合订单主表、购票人明细与用户/观演人信息。
     *
     * @param orderGetDto 订单查询参数（订单号）
     * @return 订单详情
     */
    public OrderGetVo get(OrderGetDto orderGetDto) {
        return orderQueryService.get(orderGetDto);
    }

    /**
     * 当前用户在指定节目下的订单数量（用于限购判断）。
     *
     * @param accountOrderCountDto 用户与节目参数
     * @return 订单数量
     */
    public AccountOrderCountVo accountOrderCount(AccountOrderCountDto accountOrderCountDto) {
        return orderQueryService.accountOrderCount(accountOrderCountDto);
    }

    /**
     * 订单存在性查询（内部接口）。孤儿锁座回收用它判断「Lua 已扣减但可能没建成订单」的单。
     */
    public Boolean exists(com.ticketflow.contract.dto.OrderExistsDto orderExistsDto) {
        return orderQueryService.exists(orderExistsDto);
    }

    /**
     * 读取建单完成轮询标记（{@code ORDER_MQ}）：建单事务提交后写入，保留 10 分钟。
     *
     * @param orderGetDto 订单查询参数（订单号）
     * @return 订单号字符串；未建单或标记已过期返回 null
     */
    public String getCache(OrderGetDto orderGetDto) {
        return redisCache.get(RedisKeyBuild.createRedisKey(
                ORDER_MQ, orderGetDto.getOrderNumber()), String.class);
    }

    /**
     * 丢弃订单的 Redis/DB 座位回滚入口，具体语义由缓存逆服务负责。
     */
    public boolean rollbackProgramSeatByDiscard(OrderCreateMq orderCreateMq) {
        return programCacheReverseService.tryRollbackProgramSeatByDiscard(orderCreateMq, true);
    }

    /**
     * 丢弃订单的座位/余票回滚（可裁决版本），语义见
     * {@link ProgramCacheReverseService#tryRollbackProgramSeatByDiscard}。
     *
     * @param orderCreateMq    被丢弃的建单消息
     * @param allowDbRelease   true=消费者已放弃消息，可连同节目 DB 一起恢复；false=仅处理 DB 明确未锁座的情况
     * @return true=已裁决（已释放或确认无需释放）；false=DB 可能仍在建单，需保留 PENDING 下轮再试
     */
    public boolean tryRollbackProgramSeatByDiscard(OrderCreateMq orderCreateMq, boolean allowDbRelease) {
        return programCacheReverseService.tryRollbackProgramSeatByDiscard(orderCreateMq, allowDbRelease);
    }

    /**
     * 消费者放弃建单消息后清理 PENDING 列表中的待建单记录。
     *
     * @param orderCreateMq 被放弃的建单消息
     */
    public void removePendingOrder(OrderCreateMq orderCreateMq) {
        orderLifecycleService.removePendingOrder(orderCreateMq);
    }
}
