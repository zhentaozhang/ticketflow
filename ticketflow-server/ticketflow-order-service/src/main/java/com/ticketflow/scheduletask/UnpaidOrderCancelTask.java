package com.ticketflow.scheduletask;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.constant.ProgramOrderConstant;
import com.ticketflow.dto.OrderCancelDto;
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
    private static final int TIMEOUT_MINUTES = (int) (ProgramOrderConstant.DELAY_ORDER_CANCEL_TIME_UNIT
            .toMinutes(ProgramOrderConstant.DELAY_ORDER_CANCEL_TIME)
            + ProgramOrderConstant.ORDER_CANCEL_FALLBACK_TOLERANCE_MINUTES);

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
                .ge(Order::getCreateOrderTime, DateUtils.addHour(DateUtils.now(), -24))
                .le(Order::getCreateOrderTime, DateUtils.addMinute(DateUtils.now(), -TIMEOUT_MINUTES))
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
     * 只供 {@code this::metricRegistry} 用：字段初始化表达式里不能直接读 blank final 字段，
     * 方法引用把取值推迟到执行期，见 {@link ScheduledRoundRunner} 的延迟建池说明。
     */
    private MeterRegistry metricRegistry() {
        return meterRegistry;
    }
}