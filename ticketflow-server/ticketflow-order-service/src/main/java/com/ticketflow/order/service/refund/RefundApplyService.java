package com.ticketflow.order.service.refund;

import com.ticketflow.order.service.payment.PaidRefundService;

import cn.hutool.core.bean.BeanUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.contract.client.PayClient;
import com.ticketflow.api.ApiResponse;
import com.ticketflow.order.dto.RefundApplyDto;
import com.ticketflow.order.dto.RefundAuditDto;
import com.ticketflow.contract.dto.RefundDto;
import com.ticketflow.contract.dto.RefundStatusDto;
import com.ticketflow.order.entity.Order;
import com.ticketflow.order.entity.OrderRefundApply;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.PayChannel;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.order.mapper.OrderRefundApplyMapper;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.order.enums.RefundApplyStatus;
import com.ticketflow.order.service.idempotent.IdempotentExecutor;
import com.ticketflow.order.service.statemachine.StateMachine;
import com.ticketflow.threadlocal.RequestIdentity;
import com.ticketflow.util.DateUtils;
import com.ticketflow.order.vo.RefundApplyVo;
import com.ticketflow.contract.vo.RefundStatusVo;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import com.ticketflow.redisson.lock.LockType;
import com.ticketflow.redisson.util.ServiceLockTool;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import static com.ticketflow.constant.DistributedLockConstants.UPDATE_ORDER_STATUS_LOCK;

/**
 * 用户主动退票闭环：申请 → 审核 → 渠道退款 → 订单/座位/限购收敛。
 * <p>
 * 资金顺序：先把订单推进到 {@link OrderStatus#REFUNDING}（本地可恢复的中间态），再向渠道发起退款；
 * 只有渠道确认 {@code refundStatus=2} 才把订单置为已退单并释放座位。
 * 查询未知时保持退款中，由 {@link com.ticketflow.order.schedule.RefundApplyConfirmTask} 继续确认，
 * 不把"没查到"当成失败或成功。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RefundApplyService {

    private static final String REFUND_REQUEST_PREFIX = "refund-apply:";

    /**
     * 同一笔退款向渠道重复驱动的最小间隔（秒）。
     * <p>
     * 用于「渠道查不到退款单」分支：既要允许重驱（上次可能压根没发出去），
     * 又不能每 2 分钟打一次渠道。5 分钟与确认任务的批量节奏一致。
     */
    private static final long DRIVE_MIN_INTERVAL_SECONDS = 300L;

    /**
     * 一次确认没有结论时，这条申请往后推多久再确认。
     * <p>
     * 取 180 秒：确认任务每 2 分钟跑一轮，退避略长于一个周期，避免"每轮都取到同一条、
     * 每轮都白查一次渠道"；同时不至于让渠道已经返回结果的那笔等太久。
     * 这是调度参数、不影响资金正确性——真正的时间上限由渠道侧的退款时效决定。
     */
    private static final long CONFIRM_BACKOFF_SECONDS = 180L;

    private final OrderMapper orderMapper;
    private final OrderRefundApplyMapper orderRefundApplyMapper;
    private final PayClient payClient;
    private final PaidRefundService paidRefundService;
    private final StateMachine stateMachine;
    private final TransactionTemplate transactionTemplate;
    private final IdempotentExecutor idempotentExecutor;
    private final MeterRegistry meterRegistry;
    private final com.ticketflow.idgenerator.UidGenerator uidGenerator;
    private final ServiceLockTool serviceLockTool;

    /** 获取订单分布式锁的等待上限：超时快速失败，避免请求线程长时间挂起。 */
    private static final long ORDER_LOCK_WAIT_SECONDS = 3L;

    /**
     * 用户提交退票申请。仅已支付订单可申请，金额取订单实付金额（当前只支持整单退）。
     * @throws TicketFlowFrameException 订单不存在或非本人（{@code ORDER_NOT_EXIST}）
     */
    public RefundApplyVo apply(RefundApplyDto refundApplyDto) {
        Long userId = RequestIdentity.requireUserId();
        Order order = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class)
                .eq(Order::getOrderNumber, refundApplyDto.getOrderNumber()));
        if (Objects.isNull(order) || !Objects.equals(order.getUserId(), userId)) {
            throw new TicketFlowFrameException(BaseCode.ORDER_NOT_EXIST);
        }
        OrderRefundApply existing = orderRefundApplyMapper.selectOne(Wrappers.lambdaQuery(OrderRefundApply.class)
                .eq(OrderRefundApply::getOrderNumber, order.getOrderNumber())
                .in(OrderRefundApply::getApplyStatus,
                        RefundApplyStatus.PENDING.getCode(),
                        RefundApplyStatus.REFUNDING.getCode(),
                        RefundApplyStatus.SUCCESS.getCode())
                .last("limit 1"));
        if (Objects.nonNull(existing)) {
            log.info("退票申请幂等命中 orderNumber : {} applyNo : {}", order.getOrderNumber(), existing.getApplyNo());
            return toVo(existing);
        }
        stateMachine.assertCurrent(order.getOrderStatus(), OrderStatus.PAY);

        Date now = DateUtils.now();
        OrderRefundApply apply = new OrderRefundApply();
        apply.setId(uidGenerator.getUid());
        apply.setApplyNo(uidGenerator.getUid());
        apply.setOrderNumber(order.getOrderNumber());
        apply.setUserId(userId);
        apply.setProgramId(order.getProgramId());
        apply.setRefundAmount(order.getOrderPrice());
        apply.setApplyStatus(RefundApplyStatus.PENDING.getCode());
        apply.setReason(refundApplyDto.getReason());
        apply.setCreateTime(now);
        apply.setEditTime(now);
        apply.setStatus(1);
        // PENDING 阶段还不需要确认渠道，但列是 NOT NULL；置为创建时间，审核通过时再推到"立刻可确认"。
        apply.setNextConfirmTime(now);
        try {
            orderRefundApplyMapper.insert(apply);
        } catch (DuplicateKeyException e) {
            OrderRefundApply concurrent = orderRefundApplyMapper.selectOne(
                    Wrappers.lambdaQuery(OrderRefundApply.class)
                            .eq(OrderRefundApply::getOrderNumber, order.getOrderNumber())
                            .in(OrderRefundApply::getApplyStatus,
                                    RefundApplyStatus.PENDING.getCode(),
                                    RefundApplyStatus.REFUNDING.getCode(),
                                    RefundApplyStatus.SUCCESS.getCode())
                            .last("limit 1"));
            if (concurrent != null) {
                log.info("退票申请并发重复，返回已存在申请 orderNumber : {} applyNo : {}",
                        order.getOrderNumber(), concurrent.getApplyNo());
                return toVo(concurrent);
            }
            throw e;
        }
        BusinessMetrics.increment(meterRegistry, Metrics.ORDER_REFUND_APPLY_TOTAL,
                Metrics.RESULT, Metrics.RESULT_ACCEPTED);
        log.info("退票申请已创建 orderNumber : {} applyNo : {}", order.getOrderNumber(), apply.getApplyNo());
        return toVo(apply);
    }

    /**
     * 审核退票申请。通过后先把订单推进到退款中，再调用渠道；拒绝只改申请单。
     * @throws TicketFlowFrameException 申请单不存在（{@code REFUND_APPLY_NOT_EXIST}）、状态非待审核（{@code REFUND_APPLY_STATUS_NOT_PERMIT}）、订单不存在（{@code ORDER_NOT_EXIST}）或订单状态不允许退款（{@code REFUND_ORDER_STATUS_NOT_PERMIT}）
     */
    public RefundApplyVo audit(RefundAuditDto refundAuditDto) {
        // 带 order_number（分片键）精确路由到单张物理表。
        // 这是全类最后一处只按 apply_no 查的地方——不带分片键会被广播到 16 张表再各取一条。
        OrderRefundApply apply = orderRefundApplyMapper.selectOne(Wrappers.lambdaQuery(OrderRefundApply.class)
                .eq(OrderRefundApply::getOrderNumber, refundAuditDto.getOrderNumber())
                .eq(OrderRefundApply::getApplyNo, refundAuditDto.getApplyNo()));
        if (Objects.isNull(apply)) {
            throw new TicketFlowFrameException(BaseCode.REFUND_APPLY_NOT_EXIST);
        }
        if (!Objects.equals(apply.getApplyStatus(), RefundApplyStatus.PENDING.getCode())) {
            throw new TicketFlowFrameException(BaseCode.REFUND_APPLY_STATUS_NOT_PERMIT);
        }
        Date now = DateUtils.now();
        if (!Boolean.TRUE.equals(refundAuditDto.getApproved())) {
            int rows = orderRefundApplyMapper.update(null, Wrappers.lambdaUpdate(OrderRefundApply.class)
                    // order_number 是分片键：带上它才能路由到单张物理表，
                    // 只按 apply_no 的 UPDATE 会被广播到 16 张表去执行。
                    .eq(OrderRefundApply::getOrderNumber, apply.getOrderNumber())
                    .eq(OrderRefundApply::getApplyNo, apply.getApplyNo())
                    .eq(OrderRefundApply::getApplyStatus, RefundApplyStatus.PENDING.getCode())
                    .set(OrderRefundApply::getApplyStatus, RefundApplyStatus.REJECTED.getCode())
                    .set(OrderRefundApply::getAuditRemark, refundAuditDto.getRemark())
                    .set(OrderRefundApply::getAuditTime, now)
                    .set(OrderRefundApply::getEditTime, now));
            if (rows <= 0) {
                throw new TicketFlowFrameException(BaseCode.REFUND_APPLY_STATUS_NOT_PERMIT);
            }
            BusinessMetrics.increment(meterRegistry, Metrics.ORDER_REFUND_APPLY_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_REJECTED);
            return toVo(reload(apply.getOrderNumber(), apply.getApplyNo()));
        }

        Order order = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class)
                .eq(Order::getOrderNumber, apply.getOrderNumber()));
        if (Objects.isNull(order)) {
            throw new TicketFlowFrameException(BaseCode.ORDER_NOT_EXIST);
        }
        // 审核通过：订单 PAY → REFUNDING 与申请单状态同一本地事务，避免只推进一半；
        // 支付回调和 payCheck 使用同一把订单锁，退款审核不能绕过它单独改状态。
        RLock orderLock = lockOrder(order.getOrderNumber());
        try {
            transactionTemplate.executeWithoutResult(status -> {
                // 锁内重读：审批入口的 order 是锁外读的，状态机断言必须基于锁内最新值
                Order latest = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class)
                        .eq(Order::getOrderNumber, order.getOrderNumber()));
                if (Objects.nonNull(latest) && Objects.nonNull(latest.getOrderStatus())) {
                    stateMachine.assertTransitOrSame(latest.getOrderStatus(), OrderStatus.REFUNDING.getCode());
                }
                int orderRows = orderMapper.update(null, Wrappers.lambdaUpdate(Order.class)
                        .eq(Order::getOrderNumber, order.getOrderNumber())
                        .eq(Order::getOrderStatus, OrderStatus.PAY.getCode())
                        .set(Order::getOrderStatus, OrderStatus.REFUNDING.getCode())
                        .set(Order::getEditTime, now));
                if (orderRows <= 0) {
                    throw new TicketFlowFrameException(BaseCode.REFUND_ORDER_STATUS_NOT_PERMIT);
                }
                int applyRows = orderRefundApplyMapper.update(null, Wrappers.lambdaUpdate(OrderRefundApply.class)
                        .eq(OrderRefundApply::getOrderNumber, apply.getOrderNumber())
                        .eq(OrderRefundApply::getApplyNo, apply.getApplyNo())
                        .eq(OrderRefundApply::getApplyStatus, RefundApplyStatus.PENDING.getCode())
                        .set(OrderRefundApply::getApplyStatus, RefundApplyStatus.REFUNDING.getCode())
                        .set(OrderRefundApply::getAuditRemark, refundAuditDto.getRemark())
                        .set(OrderRefundApply::getAuditTime, now)
                        // 刚进退款中：立刻允许确认一次（渠道通常几秒内就有结果）
                        .set(OrderRefundApply::getNextConfirmTime, now)
                        .set(OrderRefundApply::getEditTime, now));
                if (applyRows <= 0) {
                    throw new TicketFlowFrameException(BaseCode.REFUND_APPLY_STATUS_NOT_PERMIT);
                }
            });
        } finally {
            unlock(orderLock);
        }
        BusinessMetrics.increment(meterRegistry, Metrics.ORDER_REFUND_APPLY_TOTAL,
                Metrics.RESULT, Metrics.RESULT_APPROVED);
        // 渠道退款在订单锁之外发起：driveRefund 的幂等键是 refund-apply:{applyNo}，重复调用不会退两次
        executeRefund(apply, order);
        // 同步确认一次：渠道同步返回成功时立即收尾，未确认则留给定时任务
        return confirm(apply.getOrderNumber(), apply.getApplyNo());
    }

    /**
     * 对退款中的申请确认渠道结果。审批后立即调用一次，定时任务也会持续重试。
     * <p>
     * <b>远程调用全部在锁外</b>：
     * <ol>
     *   <li>无锁读申请单 + 订单，判断是否真的还在退款中；</li>
     *   <li><b>锁外</b> {@code queryRefundStatus}（渠道查询，数百毫秒起）与 {@code driveRefund}
     *       （渠道退款，幂等键 {@code refund-apply:{applyNo}}）；</li>
     *   <li>需要落状态时才进锁，锁内只做 {@code settlePaidRefund} / {@code revertOrderToPay} /
     *       {@code markApply*}，并在锁内重读确认状态没被别人改掉。</li>
     * </ol>
     * 渠道查询和退款驱动必须在订单锁外：锁内渠道一慢就会堵住支付回调、取消、其它实例的确认——
     * 而确认任务本身是每分钟批量跑的，一次抖动就能让锁排队排满。
     */
    public RefundApplyVo confirm(Long orderNumber, Long applyNo) {
        OrderRefundApply apply = reload(orderNumber, applyNo);
        if (Objects.isNull(apply) || !Objects.equals(apply.getApplyStatus(), RefundApplyStatus.REFUNDING.getCode())) {
            return Objects.isNull(apply) ? null : toVo(apply);
        }
        Order order = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class)
                .eq(Order::getOrderNumber, apply.getOrderNumber()));
        if (Objects.isNull(order)) {
            return toVo(apply);
        }
        // 终态分支不需要锁：它们只是把申请单补成与订单一致
        if (Objects.equals(order.getOrderStatus(), OrderStatus.PAY.getCode())) {
            markApplyFailed(apply, "订单已回退到已支付");
            return toVo(reload(orderNumber, applyNo));
        }
        if (Objects.equals(order.getOrderStatus(), OrderStatus.REFUND.getCode())) {
            markApplySuccess(apply);
            return toVo(reload(orderNumber, applyNo));
        }
        if (!Objects.equals(order.getOrderStatus(), OrderStatus.REFUNDING.getCode())) {
            return toVo(apply);
        }

        // 锁外查渠道 + 必要时重新驱动退款（幂等键保证不会重复退）
        int refundStatus = queryRefundStatus(order, apply);
        if (refundStatus == -1) {
            // 渠道侧查不到退款单（上次发起没落库/没发出去）：允许重新驱动，但必须限速。
            // 安全性不能只依赖 pay 侧 outRefundNo 幂等——
            // 本地没有计数和退避时，渠道被打的频率不受控。
            idempotentExecutor.runOnce("refund-apply-drive", String.valueOf(applyNo), DRIVE_MIN_INTERVAL_SECONDS,
                    () -> driveRefund(apply, order));
            pushNextConfirmTime(apply);
            return toVo(reload(orderNumber, applyNo));
        }
        if (refundStatus != 2 && refundStatus != 3) {
            // 处理中 / 查询未知：状态不动，把下次确认时间往后推，避免它占住本批名额。
            // （不刷新 edit_time 轮转：那会多写一次分片表，也让调度顺序被业务更新扰动。）
            pushNextConfirmTime(apply);
            return toVo(reload(orderNumber, applyNo));
        }

        RLock orderLock = lockOrder(apply.getOrderNumber());
        try {
            // 锁内重读：渠道查询那几百毫秒里订单可能已被回调或另一实例推进
            Order latest = orderMapper.selectOne(Wrappers.lambdaQuery(Order.class)
                    .eq(Order::getOrderNumber, apply.getOrderNumber()));
            if (Objects.isNull(latest)
                    || !Objects.equals(latest.getOrderStatus(), OrderStatus.REFUNDING.getCode())) {
                return toVo(reload(orderNumber, applyNo));
            }
            if (refundStatus == 2) {
                if (paidRefundService.settlePaidRefund(latest)) {
                    markApplySuccess(apply);
                }
            } else {
                revertOrderToPay(latest, apply);
            }
            return toVo(reload(orderNumber, applyNo));
        } finally {
            unlock(orderLock);
        }
    }

    private RLock lockOrder(Long orderNumber) {
        RLock lock = serviceLockTool.getLock(LockType.Reentrant, UPDATE_ORDER_STATUS_LOCK,
                new String[]{String.valueOf(orderNumber)});
        try {
            if (lock.tryLock(ORDER_LOCK_WAIT_SECONDS, TimeUnit.SECONDS)) {
                return lock;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        throw new TicketFlowFrameException(BaseCode.ORDER_STATUS_UPDATE_ERROR.getCode(),
                "订单正在被其他流程处理，请稍后重试");
    }

    private void unlock(RLock lock) {
        if (lock != null && lock.isHeldByCurrentThread()) {
            lock.unlock();
        }
    }

    /**
     * 审核通过后发起退款。结果未知时只记录，不误判；未落渠道的由确认任务重新驱动。
     */
    private void executeRefund(OrderRefundApply apply, Order order) {
        idempotentExecutor.runOnce("refund-apply-submit", String.valueOf(apply.getApplyNo()), 24 * 3600L,
                () -> driveRefund(apply, order));
    }

    /**
     * 调用渠道退款。outRefundNo 由申请单号推导，重复调用是幂等的。
     */
    private void driveRefund(OrderRefundApply apply, Order order) {
        PayChannel channel = PayChannel.getRc(order.getPayOrderType());
        if (Objects.isNull(channel)) {
            log.error("退票渠道不存在 orderNumber : {} payOrderType : {}",
                    order.getOrderNumber(), order.getPayOrderType());
            return;
        }
        RefundDto refundDto = new RefundDto();
        refundDto.setOrderNumber(String.valueOf(order.getOrderNumber()));
        refundDto.setAmount(apply.getRefundAmount());
        refundDto.setChannel(channel.getValue());
        refundDto.setReason(apply.getReason());
        refundDto.setRefundRequestId(REFUND_REQUEST_PREFIX + apply.getApplyNo());
        ApiResponse<String> response = payClient.refund(refundDto);
        if (!Objects.equals(response.getCode(), BaseCode.SUCCESS.getCode())) {
            log.error("退票渠道调用未成功，保持退款中待确认 applyNo : {} response : {}",
                    apply.getApplyNo(), response.getMessage());
        }
    }

    private int queryRefundStatus(Order order, OrderRefundApply apply) {
        RefundStatusDto refundStatusDto = new RefundStatusDto();
        refundStatusDto.setOutOrderNo(String.valueOf(order.getOrderNumber()));
        refundStatusDto.setOutRefundNo(REFUND_REQUEST_PREFIX + apply.getApplyNo());
        try {
            ApiResponse<RefundStatusVo> response = payClient.refundStatus(refundStatusDto);
            if (!Objects.equals(response.getCode(), BaseCode.SUCCESS.getCode())
                    || Objects.isNull(response.getData())) {
                return 0;
            }
            // 退款单不存在：说明上一次发起根本没落库/没发出去，允许重新驱动渠道
            return Objects.isNull(response.getData().getRefundStatus())
                    ? -1 : response.getData().getRefundStatus();
        } catch (Exception e) {
            log.warn("退票状态查询异常，保持退款中 applyNo : {}", apply.getApplyNo(), e);
            return 0;
        }
    }

    /**
     * 退款到账后的本地收尾：订单 REFUNDING → REFUND，子表同步，释放座位与限购额度。
     * 座位释放走 outbox（与取消共用同一套 DB 收敛），避免"钱退了、座位没回来"。
     */
    private void revertOrderToPay(Order order, OrderRefundApply apply) {
        // REFUNDING→PAY 是状态机里明确允许的"退款失败回退"边，这里同样要断言，
        // 否则这条边只靠 SQL 条件兜底，永远不会被状态机表验证。
        stateMachine.assertTransitOrSame(order.getOrderStatus(), OrderStatus.PAY.getCode());
        Date now = DateUtils.now();
        int rows = orderMapper.update(null, Wrappers.lambdaUpdate(Order.class)
                .eq(Order::getOrderNumber, order.getOrderNumber())
                .eq(Order::getOrderStatus, OrderStatus.REFUNDING.getCode())
                .set(Order::getOrderStatus, OrderStatus.PAY.getCode())
                .set(Order::getEditTime, now));
        if (rows > 0) {
            markApplyFailed(apply, "渠道退款失败");
        }
    }

    private void markApplyFailed(OrderRefundApply apply, String remark) {
        Date now = DateUtils.now();
        orderRefundApplyMapper.update(null, Wrappers.lambdaUpdate(OrderRefundApply.class)
                .eq(OrderRefundApply::getOrderNumber, apply.getOrderNumber())
                .eq(OrderRefundApply::getApplyNo, apply.getApplyNo())
                .eq(OrderRefundApply::getApplyStatus, RefundApplyStatus.REFUNDING.getCode())
                .set(OrderRefundApply::getApplyStatus, RefundApplyStatus.FAILED.getCode())
                .set(OrderRefundApply::getAuditRemark, remark)
                .set(OrderRefundApply::getEditTime, now));
        BusinessMetrics.increment(meterRegistry, Metrics.ORDER_REFUND_APPLY_TOTAL,
                Metrics.RESULT, Metrics.RESULT_FAIL);
    }

    private void markApplySuccess(OrderRefundApply apply) {
        Date now = DateUtils.now();
        orderRefundApplyMapper.update(null, Wrappers.lambdaUpdate(OrderRefundApply.class)
                .eq(OrderRefundApply::getOrderNumber, apply.getOrderNumber())
                .eq(OrderRefundApply::getApplyNo, apply.getApplyNo())
                .eq(OrderRefundApply::getApplyStatus, RefundApplyStatus.REFUNDING.getCode())
                .set(OrderRefundApply::getApplyStatus, RefundApplyStatus.SUCCESS.getCode())
                .set(OrderRefundApply::getRefundTime, now)
                .set(OrderRefundApply::getEditTime, now));
        BusinessMetrics.increment(meterRegistry, Metrics.ORDER_REFUND_APPLY_TOTAL,
                Metrics.RESULT, Metrics.RESULT_SUCCESS);
    }

    /**
     * 当前登录用户的退票申请列表（最近 50 条）。
     */
    public List<RefundApplyVo> listMine() {
        Long userId = RequestIdentity.requireUserId();
        return orderRefundApplyMapper.selectList(Wrappers.lambdaQuery(OrderRefundApply.class)
                        .eq(OrderRefundApply::getUserId, userId)
                        .orderByDesc(OrderRefundApply::getCreateTime)
                        .last("limit 50"))
                .stream().map(this::toVo).toList();
    }

    /**
     * 取一批"到期该确认"的退款中申请。
     * <p>
     * 按 {@code (apply_status, next_confirm_time)} 走索引取批，只取 {@code next_confirm_time <= now} 的。
     * 这样"永久处理中"的申请退避后就不会再占批次名额，也不需要靠刷新 edit_time 来轮转。
     */
    public List<OrderRefundApply> listRefunding(int limit) {
        return orderRefundApplyMapper.selectList(Wrappers.lambdaQuery(OrderRefundApply.class)
                .eq(OrderRefundApply::getApplyStatus, RefundApplyStatus.REFUNDING.getCode())
                .le(OrderRefundApply::getNextConfirmTime, DateUtils.now())
                .orderByAsc(OrderRefundApply::getNextConfirmTime)
                .last("limit " + Math.max(1, limit)));
    }

    /**
     * 确认过程抛出异常时的退避（供定时任务在 catch 里调用）。
     * <p>
     * 任务 catch 里若不推进 {@code next_confirm_time}，这条申请会在下一轮
     * 被**立刻**重新取到，持续占掉本批名额之一。如果它是"数据本身有问题"导致的永久失败，
     * 它会长期霸占一个位置，而后面真正能推进的申请排队等。
     * <p>
     * 这里不区分异常类型：无论什么原因没跑出结论，都应该往后让一让。
     * 退避只在"本轮没结论"时生效，不影响渠道真正返回结果时的正常推进。
     */
    public void markConfirmAttemptFailed(Long orderNumber, Long applyNo) {
        OrderRefundApply apply = new OrderRefundApply();
        apply.setOrderNumber(orderNumber);
        apply.setApplyNo(applyNo);
        pushNextConfirmTime(apply);
    }

    /**
     * 本轮没有结论：把这条的下次确认时间往后推，不动业务状态。
     * <p>
     * 调度用显式游标 {@code next_confirm_time}，不能用 {@code order by edit_time asc} 轮转：
     * 刷新 edit_time 每确认一次就要写一次这张分片表，还把"调度游标"和"最后修改时间"
     * 混在同一个字段上，任何业务更新都会意外改变调度顺序。
     * 显式游标只推这一列，语义单一，且 {@code (apply_status, next_confirm_time)} 上有索引，
     * 取批不再依赖全表排序。
     */
    private void pushNextConfirmTime(OrderRefundApply apply) {
        try {
            orderRefundApplyMapper.update(null, Wrappers.lambdaUpdate(OrderRefundApply.class)
                    .eq(OrderRefundApply::getOrderNumber, apply.getOrderNumber())
                    .eq(OrderRefundApply::getApplyNo, apply.getApplyNo())
                    .eq(OrderRefundApply::getApplyStatus, RefundApplyStatus.REFUNDING.getCode())
                    .set(OrderRefundApply::getNextConfirmTime,
                            DateUtils.addSecond(DateUtils.now(), (int) CONFIRM_BACKOFF_SECONDS)));
        } catch (Exception e) {
            // 只是调度顺序优化，失败不影响资金正确性（下一轮会立刻再取到它）
            log.warn("推进退票确认时间失败 applyNo : {}", apply.getApplyNo(), e);
        }
    }

    /**
     * 重载申请单。
     * <p>
     * 必须带 {@code order_number}（分片键）：只按 {@code apply_no} 查会广播到 16 张物理表，
     * 再各取一条回来。所有调用点都能从手上已有的 apply 对象拿到 orderNumber。
     */
    private OrderRefundApply reload(Long orderNumber, Long applyNo) {
        return orderRefundApplyMapper.selectOne(Wrappers.lambdaQuery(OrderRefundApply.class)
                .eq(OrderRefundApply::getOrderNumber, orderNumber)
                .eq(OrderRefundApply::getApplyNo, applyNo));
    }

    private RefundApplyVo toVo(OrderRefundApply apply) {
        RefundApplyVo vo = new RefundApplyVo();
        BeanUtil.copyProperties(apply, vo);
        return vo;
    }
}
