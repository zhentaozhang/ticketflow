package com.ticketflow.order.schedule;

import com.ticketflow.order.entity.Order;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.order.service.enums.PaymentReconcileResult;
import com.ticketflow.order.service.enums.ReconciliationStatus;
import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.order.service.refund.OrderRefundService;
import com.ticketflow.redisson.servicelock.LockType;
import com.ticketflow.util.DateUtils;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.scheduling.ScheduledRoundRunner;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

import static com.ticketflow.core.DistributedLockConstants.PAYMENT_RECONCILE_TASK_LOCK;

/**
 * 支付对账定时任务：兜住"回调丢了但钱到了"的资损口子。
 * <p>
 * 背景：支付的实时链路只有"渠道回调"一条。而回调可能彻底丢（渠道发了、我们没收到，
 * 渠道的重试阶梯也跑完了），这时候会出现最坏的结果：<b>用户付了钱、订单却被超时取消</b>，
 * 而且没有任何东西会去发现它（库存那边有对账，支付这边一直没有）。
 * <p>
 * 路由：扫"最近取消、且还没做过支付对账"的订单，逐笔向渠道确认真实结果：
 * <ul>
 *   <li>渠道没收到钱 → 正常（取消的订单里绝大多数都是这样），标记对账完成；</li>
 *   <li>渠道收了钱 → 退款（唯一的补救方式，见 {@link OrderRefundService#reconcilePayment}）；</li>
 *   <li>查渠道失败 → <b>不</b>标记对账完成，下一轮重试。</li>
 * </ul>
 * 所以每笔订单最多问渠道一次，不会反复打扰渠道接口。
 * <p>
 * <b>已知的规模局限</b>：这里是"逐单查渠道"。渠道查询接口有配额，且抢票场景下被取消的订单量很大
 * （大部分订单本来就不会支付），所以这套做法适合当前规模，不适合直接搬到大流量生产环境。
 * 生产上应该走"按时间段批量对账"（渠道对账文件 / 批量查询接口）——那时对账的输入是
 * 渠道的交易流水，而不是"我们的订单列表"，逐单查询只留给用户主动查询和投诉场景。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PaymentReconciliationTask {

    /**
     * 新鲜窗：取消不足 30 分钟的订单优先核对（离"钱可能正在到账"最近）。
     * <p>
     * 窗口本身不是"职责边界"——窗口外的存量由 {@link #reconcileBacklogCancelledOrders()} 持续补扫，
     * 否则一笔订单只要在取消后 30 分钟内没被扫到，就永久没人再核对它。
     */
    private static final int SCAN_WINDOW_MINUTES = 30;

    /**
     * 「退款已受理、渠道还没确认到账」的订单重试窗口（24 小时）。
     * <p>
     * 这类订单已经脱离上面 30 分钟的「未对账」窗口（它们被标记成对账有问题），必须单独扫：
     * 否则会出现「系统显示已取消、钱却没退」的静默差异——用户没收到退款，系统里也没有任何东西再去找它。
     * 超过这个窗口仍没确认的，说明渠道一直没给出结果，只能叫人工，不要再无限打扰渠道接口。
     */
    private static final int REFUND_CONFIRM_WINDOW_MINUTES = 24 * 60;

    /**
     * 单轮最多核对多少笔。逐单查渠道是外部调用，必须限量，不能把一轮变成一次全量扫描。
     * <p>
     * 可配置：渠道配额与积压量随环境变化，硬编码 50 无法按现场调大/调小。
     * 默认 50 保持既有行为；调大前须确认渠道查询配额，避免把外部接口打爆。
     */
    @Value("${ticketflow.payment-reconcile-task.batch-size:50}")
    private int batchSize;

    /**
     * 存量补扫的时间下界（天）。分片广播下，没有下界的 backlog 查询会随订单量线性变慢；
     * 超过保留期的订单由数据治理任务归档，不再参与实时对账。
     */
    @Value("${ticketflow.payment-reconcile-task.backlog-days:30}")
    private int backlogDays;

    private final OrderRefundService orderRefundService;
    private final OrderMapper orderMapper;
    private final MeterRegistry meterRegistry;
    private final ServiceLockTool serviceLockTool;
    private static final String[] LOCK_KEYS = {"all"};

    /**
     * 单轮执行骨架：单线程 + 不排队 + 多实例互斥 + 跳过/异常记指标，见 {@link ScheduledRoundRunner}。
     * <p>
     * 这个任务会真的去问渠道（渠道接口有配额），所以多实例互斥是必须的：
     * 同一批订单被问两遍不只是浪费配额，还可能让对账结论互相覆盖。
     */
    private final ScheduledRoundRunner runner = ScheduledRoundRunner.create(
            "payment-reconcile-task", Metrics.PAYMENT_RECONCILE_TOTAL, this::metricRegistry);

    @PreDestroy
    public void shutdown() {
        runner.shutdown();
    }

    /**
     * 每 2 分钟一轮。窗口 30 分钟，所以一笔订单从取消到被核对，最多等 2 分钟。
     */
    @Scheduled(cron = "20 0/2 * * * ? ")
    public void paymentReconciliation() {
        runner.submit(
                () -> serviceLockTool.getLock(LockType.Reentrant, PAYMENT_RECONCILE_TASK_LOCK, LOCK_KEYS),
                "其它实例正在执行支付对账，本轮跳过",
                this::reconcile);
    }

    private void reconcile() {
        // 新鲜窗优先：刚取消的订单离"钱可能正在到账"最近，晚一轮就是资损。
        boolean freshDrained = reconcileRecentCancelledOrders();
        // 新鲜窗排空了才往后推进存量。没排空还去啃存量，只会让新取消的订单排队更久。
        if (freshDrained) {
            reconcileBacklogCancelledOrders();
        }
        retryUnconfirmedRefunds();
    }

    /**
     * 第一段 A：最近取消、且还没做过支付对账的订单，逐笔向渠道确认真实结果。
     *
     * @return 新鲜窗是否已排空（本轮没扫满一批）。没排空说明系统正跟不上，本轮不再往后推进存量。
     */
    private boolean reconcileRecentCancelledOrders() {
        List<Order> candidates = orderMapper.selectList(Wrappers.lambdaQuery(Order.class)
                .eq(Order::getOrderStatus, OrderStatus.CANCEL.getCode())
                .eq(Order::getPayReconciliationStatus, ReconciliationStatus.RECONCILIATION_NO.getCode())
                .ge(Order::getCancelOrderTime, DateUtils.addMinute(DateUtils.now(), -SCAN_WINDOW_MINUTES))
                .orderByAsc(Order::getCancelOrderTime)
                .last("limit " + Math.max(1, batchSize)));
        if (Objects.isNull(candidates) || candidates.isEmpty()) {
            return true;
        }
        processCandidates(candidates, "");
        return candidates.size() < Math.max(1, batchSize);
    }

    /**
     * 第一段 B：窗口外的存量（取消时间早于 30 分钟的未对账订单），每轮补一批。
     * <p>
     * <b>为什么必须有这一段</b>：只扫固定窗口等于「过了窗口就永久不再核对」。
     * 一笔订单若在取消后的 30 分钟内恰好没被扫到（渠道查不到、任务在重启、流量把批次挤满），
     * 就再也不会有人来核对它——钱收了、单取消了、没人发现，正好是最坏的那种差异。
     * <p>
     * 这段让候选集按「取消时间升序」持续被消费：核对出结果就标记对账完成、离开候选集，
     * 等价于一个不断向前推进的游标，且不需要额外存游标状态（进度就在订单表里）。
     * <p>
     * 代价要说清楚：一直核对失败（例如渠道长期不可用）的那批订单会占住队头，
     * 让存量推进停滞。这是刻意选择——它们正是最需要被反复核对的对象，
     * 与其静默跳过，不如积压暴露出来（见下面的 warn）。
     */
    private void reconcileBacklogCancelledOrders() {
        List<Order> candidates = orderMapper.selectList(Wrappers.lambdaQuery(Order.class)
                .eq(Order::getOrderStatus, OrderStatus.CANCEL.getCode())
                .eq(Order::getPayReconciliationStatus, ReconciliationStatus.RECONCILIATION_NO.getCode())
                .lt(Order::getCancelOrderTime, DateUtils.addMinute(DateUtils.now(), -SCAN_WINDOW_MINUTES))
                .ge(Order::getCancelOrderTime, DateUtils.addDay(DateUtils.now(), -Math.max(1, backlogDays)))
                .orderByAsc(Order::getCancelOrderTime)
                .last("limit " + Math.max(1, batchSize)));
        if (Objects.isNull(candidates) || candidates.isEmpty()) {
            return;
        }
        processCandidates(candidates, "backlog_");
        if (candidates.size() >= Math.max(1, batchSize)) {
            log.warn("支付对账存量未排空：本轮又核对了一批 {} 笔窗口外的取消订单，仍有积压。"
                    + "请检查渠道查询是否持续失败，或下调单轮批量/缩短扫描周期", Math.max(1, batchSize));
        }
    }

    /**
     * 逐笔核对一批订单：查渠道 → 有结论的标记对账完成 → 计数打点。
     *
     * @param metricPrefix 指标前缀（存量批次用 {@code backlog_} 区分，免得看板上分不清是新鲜窗还是补扫）
     * @return 其中被判定「渠道已支付、已退款」的笔数
     */
    private int processCandidates(List<Order> candidates, String metricPrefix) {
        int refunded = 0;
        for (Order order : candidates) {
            try {
                PaymentReconcileResult result = orderRefundService.reconcilePayment(order);
                if (result.isSettled()) {
                    orderRefundService.markPaymentReconciled(order.getOrderNumber(),
                            ReconciliationStatus.RECONCILIATION_SUCCESS);
                }
                if (Objects.equals(result, PaymentReconcileResult.REFUNDED)) {
                    refunded++;
                }
                BusinessMetrics.increment(meterRegistry, Metrics.PAYMENT_RECONCILE_TOTAL,
                        Metrics.RESULT, metricPrefix + result.name().toLowerCase());
            } catch (Exception e) {
                // 单笔异常不影响后面的订单；不标记对账完成，下一轮会重试
                log.error("支付对账单笔核对异常 orderNumber : {}", order.getOrderNumber(), e);
                BusinessMetrics.increment(meterRegistry, Metrics.PAYMENT_RECONCILE_TOTAL,
                        Metrics.RESULT, Metrics.RESULT_ERROR);
            }
        }
        if (refunded > 0) {
            // 出现"渠道已支付但本地已取消"说明回调在丢，这是要叫人的信号
            log.warn("支付对账本轮发现 {} 笔“渠道已支付但本地已取消”的订单，已退款。回调可能存在丢失", refunded);
        }
        return refunded;
    }

    /**
     * 第二段：重试「退款已受理但渠道还没确认到账」的订单。
     * <p>
     * 顺序刻意是「先只查退款单状态，必要时才重新驱动渠道」：查询是幂等读操作，重新退款才是有资金含义的写操作。
     * 退款单号由订单号 + 金额推导（见 OrderRefundService#reconfirmRefund），重试复用同一个幂等键，不会退第二次款。
     */
    private void retryUnconfirmedRefunds() {
        List<Order> candidates = orderMapper.selectList(Wrappers.lambdaQuery(Order.class)
                .eq(Order::getOrderStatus, OrderStatus.CANCEL.getCode())
                .eq(Order::getPayReconciliationStatus, ReconciliationStatus.RECONCILIATION_FAIL.getCode())
                .ge(Order::getCancelOrderTime, DateUtils.addMinute(DateUtils.now(), -REFUND_CONFIRM_WINDOW_MINUTES))
                .orderByAsc(Order::getCancelOrderTime)
                .last("limit " + Math.max(1, batchSize)));
        if (Objects.isNull(candidates) || candidates.isEmpty()) {
            reportStaleUnconfirmedRefunds();
            return;
        }
        int confirmed = 0;
        for (Order order : candidates) {
            try {
                // 先只查退款单状态（无渠道写操作）：已确认到账的直接收尾
                if (orderRefundService.reconfirmRefund(order)) {
                    orderRefundService.markPaymentReconciled(order.getOrderNumber(),
                            ReconciliationStatus.RECONCILIATION_SUCCESS);
                    confirmed++;
                    BusinessMetrics.increment(meterRegistry, Metrics.PAYMENT_RECONCILE_TOTAL,
                            Metrics.RESULT, Metrics.RESULT_SUCCESS);
                    continue;
                }
                // 还没确认到账：必要时重新驱动一次渠道退款（幂等键保证不会退第二次款）
                PaymentReconcileResult result = orderRefundService.reconcilePayment(order);
                if (Objects.equals(result, PaymentReconcileResult.REFUNDED)) {
                    orderRefundService.markPaymentReconciled(order.getOrderNumber(),
                            ReconciliationStatus.RECONCILIATION_SUCCESS);
                    confirmed++;
                }
                BusinessMetrics.increment(meterRegistry, Metrics.PAYMENT_RECONCILE_TOTAL,
                        Metrics.RESULT, "refund_" + result.name().toLowerCase());
            } catch (Exception e) {
                log.error("退款确认重试单笔异常 orderNumber : {}", order.getOrderNumber(), e);
                BusinessMetrics.increment(meterRegistry, Metrics.PAYMENT_RECONCILE_TOTAL,
                        Metrics.RESULT, Metrics.RESULT_ERROR);
            }
        }
        if (confirmed > 0) {
            log.info("退款确认重试本轮确认到账 {} 笔，剩余 {} 笔仍待确认", confirmed, candidates.size() - confirmed);
        }
        reportStaleUnconfirmedRefunds();
    }

    /**
     * 超出重试窗口仍未确认到账的退款：不再自动重试，留一条告警日志等人去渠道侧查单。
     */
    private void reportStaleUnconfirmedRefunds() {
        try {
            Long staleCount = orderMapper.selectCount(Wrappers.lambdaQuery(Order.class)
                    .eq(Order::getOrderStatus, OrderStatus.CANCEL.getCode())
                    .eq(Order::getPayReconciliationStatus, ReconciliationStatus.RECONCILIATION_FAIL.getCode())
                    .lt(Order::getCancelOrderTime,
                            DateUtils.addMinute(DateUtils.now(), -REFUND_CONFIRM_WINDOW_MINUTES)));
            if (Objects.nonNull(staleCount) && staleCount > 0) {
                log.error("有 {} 笔订单退款受理超过 {} 分钟仍未确认到账，已停止自动重试，需要人工核对渠道退款单",
                        staleCount, REFUND_CONFIRM_WINDOW_MINUTES);
                BusinessMetrics.increment(meterRegistry, Metrics.PAYMENT_RECONCILE_TOTAL,
                        Metrics.RESULT, Metrics.RESULT_UNCONFIRMED);
            }
        } catch (Exception e) {
            log.warn("统计超窗未确认退款失败", e);
        }
    }

    /**
     * 只供 {@code this::metricRegistry} 用：字段初始化表达式里不能直接读 blank final 字段，
     * 方法引用把取值推迟到执行期，见 {@link ScheduledRoundRunner} 的延迟建池说明。
     */
    private MeterRegistry metricRegistry() {
        return meterRegistry;
    }
}