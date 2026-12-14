package com.ticketflow.scheduletask;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.constant.ProgramOrderConstant;
import com.ticketflow.client.PayClient;
import com.ticketflow.common.ApiResponse;
import com.ticketflow.dto.OrderCancelDto;
import com.ticketflow.dto.TradeCheckDto;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.PayBillStatus;
import com.ticketflow.enums.PayChannel;
import com.ticketflow.vo.TradeCheckVo;
import com.ticketflow.entity.Order;
import com.ticketflow.enums.OrderStatus;
import com.ticketflow.mapper.OrderMapper;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.redisson.servicelock.LockType;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.service.OrderService;
import com.ticketflow.scheduling.ScheduledRoundRunner;
import com.ticketflow.util.DateUtils;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

import static com.ticketflow.core.DistributedLockConstants.UNPAID_ORDER_CANCEL_TASK_LOCK;

/**
 * 超时未支付订单定时兜底关单任务（双轨制保障）。
 * <p>
 * 背景：正常情况下订单由 Redisson 延迟队列在到期后实时触发取消关单。
 * 但若遇网络瞬断、延迟队列消息丢失或消费异常，未支付订单可能永远停留在 NO_PAY 状态，
 * 导致座位与余票库存形成僵尸占用。
 * <p>
 * 本任务作为兜底第二轨：
 * 定时（每 5 分钟）扫描创建时间超过超时窗口仍处于 NO_PAY 状态的订单，
 * 逐笔调用带分布式锁与 CAS 乐观锁保护的 {@link OrderService#cancel} 安全释放库存与座位。
 * <p>
 * 超时窗口由 {@link ProgramOrderConstant#DELAY_ORDER_CANCEL_TIME} 派生，
 * 确保兜底任务与延迟队列使用同一失效口径，不引入第二套超时定义。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UnpaidOrderCancelTask {

    /**
     * 判定为超时未支付的窗口（分钟）= 延迟队列的订单失效时长 + 兜底容差。
     * <p>
     * 从 {@link ProgramOrderConstant} 派生，与延迟队列共用同一口径：正常路径在
     * DELAY_ORDER_CANCEL_TIME 到期关单，本任务仅在其后 ORDER_CANCEL_FALLBACK_TOLERANCE_MINUTES
     * 介入，避免与延迟队列在同一时刻重复关单。
     */
    /**
     * 延迟队列的订单失效时长（分钟），默认 2，与 {@link ProgramOrderConstant#DELAY_ORDER_CANCEL_TIME} 一致。
     * <p>
     * 做成可配置是为了压测：每单落库后固定 2 分钟就会生成一条"取消"任务，250 rps 时
     * 取消流水线与建单抢同一批数据库连接（实测 4085 次连接池超时全部来自取消消费者）。
     * 压测档放大到 30 分钟后，测到的是纯建单能力；生产保持默认 2 分钟不变。
     * <b>必须与 program 侧的 ticketflow.order.cancel-delay-minutes 同值</b>，否则两条轨道窗口错位。
     */
    @Value("${ticketflow.order.cancel-delay-minutes:2}")
    private int cancelDelayMinutes = (int) (ProgramOrderConstant.DELAY_ORDER_CANCEL_TIME_UNIT
            .toMinutes(ProgramOrderConstant.DELAY_ORDER_CANCEL_TIME));

    /**
     * 判定为超时未支付的窗口（分钟）= 延迟队列失效时长 + 兜底容差。
     * 兜底任务必须晚于延迟队列介入，避免同一时刻重复关单。
     */
    int timeoutMinutes() {
        return cancelDelayMinutes + ProgramOrderConstant.ORDER_CANCEL_FALLBACK_TOLERANCE_MINUTES;
    }

    private static final String[] LOCK_KEYS = {"all"};

    /**
     * 单轮最多补偿处理笔数，防止大促尖峰期单次扫表过载。
     * <p>
     * 在 16 张物理表广播扫描下，单轮笔数直接决定关单速率（每 5 分钟一轮）：
     * 太小会让大促后的未支付订单积压、座位迟迟不释放，所以做成可配置，默认 50。
     * SQL 侧用 {@code Math.max(1, batchSize)} 兜住 0/负数的非法 limit。
     */
    @Value("${ticketflow.cancel-task.batch-size:50}")
    private int batchSize;

    private final OrderService orderService;
    private final OrderMapper orderMapper;
    private final PayClient payClient;
    private final ServiceLockTool serviceLockTool;
    /**
     * 兜底关单指标。原先本类一条指标都没有：僵尸订单被关掉多少、有没有跑过，
     * 在监控上完全看不出来——而这个任务的产出恰恰是「第一轨（延迟队列）漏了多少单」。
     */
        private final MeterRegistry meterRegistry;

    /**
     * 单轮执行骨架（单线程不排队 + 多实例互斥 + 跳过/异常记指标），见 {@link ScheduledRoundRunner}。
     */
    private final ScheduledRoundRunner runner = ScheduledRoundRunner.create(
            "unpaid-order-cancel-task", Metrics.UNPAID_ORDER_CANCEL_TOTAL, this::metricRegistry);

    @PreDestroy
    public void shutdown() {
        runner.shutdown();
    }

    /**
     * 每 5 分钟执行一轮
     */
    @Scheduled(cron = "10 0/5 * * * ?")
    public void runCancelTask() {
        runner.submit(
                () -> serviceLockTool.getLock(LockType.Reentrant, UNPAID_ORDER_CANCEL_TASK_LOCK, LOCK_KEYS),
                "其他实例正在执行超时未支付订单兜底关单，本轮跳过",
                this::processTimeoutOrders);
    }

    public void processTimeoutOrders() {
        List<Order> timeoutOrders = orderMapper.selectList(Wrappers.lambdaQuery(Order.class)
                .eq(Order::getOrderStatus, OrderStatus.NO_PAY.getCode())
                .le(Order::getCreateOrderTime, DateUtils.addMinute(DateUtils.now(), -timeoutMinutes()))
                .orderByAsc(Order::getCreateOrderTime)
                .last("limit " + Math.max(1, batchSize)));

        if (Objects.isNull(timeoutOrders) || timeoutOrders.isEmpty()) {
            BusinessMetrics.increment(meterRegistry, Metrics.UNPAID_ORDER_CANCEL_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_EMPTY);
            return;
        }

        log.info("超时未支付订单定时关单任务扫出 {} 笔僵尸订单，准备执行兜底关单", timeoutOrders.size());
        int successCount = 0;
        for (Order order : timeoutOrders) {
            try {
                // 关单前的硬门：先问渠道这笔到底付没付。
                // 回调彻底丢失时，pay 账单会被主动查单任务补成已支付，但那条链路只改账单、
                // 不会通知订单；如果这里直接关单，用户付了钱却被关单，随后只能等对账退款
                // ——「付了钱拿不到票」的高频投诉来源。问渠道比等账单状态更可靠：
                // 它绕过了账单侧候选集的排队，且渠道才是资金事实的权威。
                if (isPaidAtChannel(order)) {
                    // 不能只记一条日志就放过：前端轮询是唯一会补状态的入口，
                    // 用户付款后直接关浏览器时没有任何东西会再触发它。这里直接走无归属校验的
                    // 内部收敛路径，把「钱已收、订单仍 NO_PAY」当场补成 PAY。
                    boolean converged;
                    try {
                        converged = orderService.convergePaidOrder(order.getOrderNumber());
                    } catch (Exception e) {
                        log.error("渠道已确认收款但订单补正异常 orderNumber : {}", order.getOrderNumber(), e);
                        converged = false;
                    }
                    if (converged) {
                        log.warn("渠道已确认收款但订单仍是未支付，已补正订单状态 orderNumber : {}",
                                order.getOrderNumber());
                        BusinessMetrics.increment(meterRegistry, Metrics.UNPAID_ORDER_CANCEL_TOTAL,
                                Metrics.RESULT, Metrics.RESULT_PAID_CONVERGED);
                    } else {
                        log.error("渠道已确认收款但订单状态补正失败，保留告警并等待下轮重试 orderNumber : {}",
                                order.getOrderNumber());
                        BusinessMetrics.increment(meterRegistry, Metrics.UNPAID_ORDER_CANCEL_TOTAL,
                                Metrics.RESULT, Metrics.RESULT_PAID_CONVERGE_FAILED);
                    }
                    continue;
                }
                OrderCancelDto cancelDto = new OrderCancelDto();
                cancelDto.setOrderNumber(order.getOrderNumber());
                boolean cancelled = orderService.cancel(cancelDto);
                if (cancelled) {
                    successCount++;
                }
            } catch (Exception e) {
                // 单笔失败不阻断后续订单，下轮对账重试
                log.error("超时未支付订单兜底关单失败 orderNumber : {}", order.getOrderNumber(), e);
            }
        }
        log.info("超时未支付订单定时关单完成，成功关单数 : {}/{}", successCount, timeoutOrders.size());
        BusinessMetrics.increment(meterRegistry, Metrics.UNPAID_ORDER_CANCEL_TOTAL,
                Metrics.RESULT, Metrics.RESULT_SUCCESS);
    }

    /**
     * 关单前的渠道硬门。
     * <p>
     * 只把「渠道明确说已支付」当作拦截条件；查询失败/未知/渠道不支持时一律维持原关单行为
     * —— 兜底任务的职责是释放僵尸库存，不能因为一次渠道抖动就把关单整体停掉（那会让座位永远锁死）。
     */
    private boolean isPaidAtChannel(Order order) {
        if (Objects.isNull(order.getPayOrderType())) {
            return false;
        }
        try {
            TradeCheckDto tradeCheckDto = new TradeCheckDto();
            tradeCheckDto.setOutTradeNo(String.valueOf(order.getOrderNumber()));
            PayChannel payChannel = PayChannel.getRc(order.getPayOrderType());
            if (Objects.isNull(payChannel)) {
                return false;
            }
            tradeCheckDto.setChannel(payChannel.getValue());
            ApiResponse<TradeCheckVo> response = payClient.tradeCheck(tradeCheckDto);
            if (Objects.isNull(response) || !Objects.equals(response.getCode(), BaseCode.SUCCESS.getCode())
                    || Objects.isNull(response.getData())) {
                return false;
            }
            // 只认“查单成功 + 渠道已支付”。pay-service 在金额不一致时会返回 success=false
            // 但 VO 里仍带着渠道状态码；只看状态码会把「金额对不上」误判成「已收款」，
            // 进而把订单补成已支付——那是一条没有退款入口的死路。
            return response.getData().isSuccess()
                    && Objects.equals(response.getData().getPayBillStatus(), PayBillStatus.PAY.getCode());
        } catch (Exception e) {
            log.warn("关单前查询渠道支付状态失败，维持原关单行为 orderNumber : {}", order.getOrderNumber(), e);
            return false;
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
