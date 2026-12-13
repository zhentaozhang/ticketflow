package com.ticketflow.scheduletask;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.entity.PayBill;
import com.ticketflow.entity.RefundBill;
import com.ticketflow.enums.RefundStatus;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import io.micrometer.core.instrument.MeterRegistry;
import com.ticketflow.mapper.PayBillMapper;
import com.ticketflow.mapper.RefundBillMapper;
import com.ticketflow.pay.PayStrategyContext;
import com.ticketflow.pay.PayStrategyHandler;
import com.ticketflow.pay.RefundResult;
import com.ticketflow.service.RefundBillReconciler;
import com.ticketflow.redisson.servicelock.LockType;
import com.ticketflow.util.DateUtils;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.scheduling.ScheduledRoundRunner;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

import static com.ticketflow.core.DistributedLockConstants.REFUND_CHECK_TASK_LOCK;

/**
 * 退款状态确认定时任务（默认每5分钟）。
 *
 * <p>轮询两类退款单：
 * <ul>
 *   <li>1 处理中（微信退款可能异步完成）：查渠道，成功则落库并累计判断账单是否可置 REFUND；</li>
 *   <li>0 受理待确认：退款调用发出去了但没拿到结果（超时/进程崩溃）。这类单的钱可能已经退给用户，
 *       既不能当成功也不能当失败，只能<b>主动查渠道</b>确认；</li>
 * </ul>
 * 渠道明确失败的置终态（3）并打指标告警，避免对同一退款单无限重试。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RefundCheckTask {

    /**
     * 单轮最多确认多少笔：退款单会持续累积 0 态单，不限量会让一轮变成全表扫描
     */
    private static final int CHECK_BATCH_SIZE = 200;

    private final RefundBillMapper refundBillMapper;
    private final PayBillMapper payBillMapper;
    private final PayStrategyContext payStrategyContext;
    private final RefundBillReconciler refundBillReconciler;
    private final ServiceLockTool serviceLockTool;
    /**
     * 退款确认指标（registry 缺失时静默降级）
     */
        private final MeterRegistry meterRegistry;

    /**
     * 0 态退款单超过这个时长仍未确认，说明渠道一直没给出结果，必须叫人
     */
    private static final long ACCEPT_ALERT_MINUTES = 24 * 60L;

    private static final String[] LOCK_KEYS = {"all"};

    /**
     * 单轮执行骨架：单线程 + 不排队 + 多实例互斥 + 跳过/异常记指标，见 {@link ScheduledRoundRunner}。
     * <p>
     * 原先这里用的是 {@code BusinessThreadPool}（业务共用的舱壁池）：抢票尖峰期池满会直接抛拒绝异常，
     * 这一轮退款确认就没了——而退款确认恰恰是"钱可能已经退出去了"的时候最该跑的。
     * 换成本类自己的单线程池之后，最坏情况只是"上一轮没跑完，这一轮跳过"，不会丢轮次。
     */
    private final ScheduledRoundRunner runner = ScheduledRoundRunner.create(
            "refund-check-task", Metrics.PAY_REFUND_CHECK_TOTAL, this::metricRegistry);

    @PreDestroy
    public void shutdown() {
        runner.shutdown();
    }

    @Scheduled(cron = "05 0/5 * * * ?")
    public void refundCheckTask() {
        runner.submit(
                () -> serviceLockTool.getLock(LockType.Reentrant, REFUND_CHECK_TASK_LOCK, LOCK_KEYS),
                "其他实例正在执行退款状态确认任务，本轮跳过",
                this::processPendingRefunds);
    }

    /**
     * 处理所有处理中的退款单。独立成 public 方法便于单元测试直接调用。
     * 注意：与 PayService.refund 并发执行时不持有 COMMON_PAY 锁，
     * 翻转账单状态使用条件更新（eq PAY）防覆盖；超退由渠道侧
     * "退款金额不得超过原订单金额"校验兜底。
     */
    public void processPendingRefunds() {
        try {
            // 0 态（受理待确认）与 1 态（处理中）都要查渠道：0 态的钱可能已经退出去了
            List<RefundBill> refundBillList = refundBillMapper.selectList(
                    Wrappers.lambdaQuery(RefundBill.class)
                            .in(RefundBill::getRefundStatus,
                                    RefundStatus.REFUND_ACCEPT.getCode(),
                                    RefundStatus.REFUND_PROCESSING.getCode())
                            .eq(RefundBill::getStatus, 1)
                            .orderByAsc(RefundBill::getCreateTime)
                            .last("limit " + CHECK_BATCH_SIZE));
            if (refundBillList.isEmpty()) {
                return;
            }
            log.info("退款状态确认任务执行，待确认退款单数量 : {}", refundBillList.size());
            for (RefundBill refundBill : refundBillList) {
                try {
                    checkRefund(refundBill);
                } catch (Exception e) {
                    log.error("退款状态确认异常 refundBillId : {}", refundBill.getId(), e);
                    BusinessMetrics.increment(meterRegistry, Metrics.PAY_REFUND_CHECK_TOTAL,
                            Metrics.RESULT, Metrics.RESULT_ERROR);
                }
            }
        } catch (Exception e) {
            log.error("refund check task error", e);
        }
    }

    private void checkRefund(RefundBill refundBill) {
        PayBill payBill = payBillMapper.selectOne(Wrappers.lambdaQuery(PayBill.class)
                .eq(PayBill::getOutOrderNo, refundBill.getOutOrderNo())
                .eq(PayBill::getId, refundBill.getPayBillId()));
        if (Objects.isNull(payBill)) {
            log.error("退款确认：支付账单不存在 refundBillId : {}", refundBill.getId());
            BusinessMetrics.increment(meterRegistry, Metrics.PAY_REFUND_CHECK_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_ERROR);
            return;
        }
        PayStrategyHandler payStrategyHandler = payStrategyContext.get(payBill.getPayChannel());
        RefundResult refundResult =
                payStrategyHandler.queryRefund(payBill.getOutOrderNo(), refundBill.getOutRefundNo());
        if (Objects.equals(refundResult.getRefundStatus(), RefundStatus.REFUND_SUCCESS.getCode())) {
            // 退款成功：回填退款单，累计已退达到支付金额则账单置为已退款（与退款接口共用同一口径）
            refundBillReconciler.applyResult(refundBill, RefundStatus.REFUND_SUCCESS.getCode(), payBill);
            BusinessMetrics.increment(meterRegistry, Metrics.PAY_REFUND_CHECK_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_SUCCESS);
            return;
        }
        alertIfStaleAccepted(refundBill, refundResult);
        if (refundResult.isUnknown()) {
            // 查询本身失败/返回不可判定：保持 0/1 态，下轮继续查。
            // 旧实现把这种情况当"渠道明确失败"置 3，等于一次查询抖动就把可能已退出去的钱记成失败。
            log.warn("退款查询结果未知，保持原状态待下轮确认 refundBillId : {} outRefundNo : {} message : {}",
                    refundBill.getId(), refundBill.getOutRefundNo(), refundResult.getMessage());
            BusinessMetrics.increment(meterRegistry, Metrics.PAY_REFUND_CHECK_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_UNKNOWN);
            return;
        }
        if (Objects.equals(refundResult.getRefundStatus(), RefundStatus.REFUND_PROCESSING.getCode())) {
            // 仍在处理中，留待下轮轮询
            log.info("退款仍在处理中 refundBillId : {} outRefundNo : {}",
                    refundBill.getId(), refundBill.getOutRefundNo());
            BusinessMetrics.increment(meterRegistry, Metrics.PAY_REFUND_CHECK_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_PROCESSING);
            return;
        }
        // 渠道明确失败/关闭/查不到：置终态并告警，避免无限重试。
        // 0 态单走到这里说明渠道侧没有这笔退款（钱没有退出去），置 3 后订单侧可用同一幂等键重入；
        // 若渠道其实已退款却查不到，属于渠道侧异常，指标与日志是唯一的人工入口
        log.error("退款确认失败 refundBillId : {} outRefundNo : {} message : {}",
                refundBill.getId(), refundBill.getOutRefundNo(), refundResult.getMessage());
        RefundBill updateRefundBill = new RefundBill();
        updateRefundBill.setRefundStatus(RefundStatus.REFUND_FAIL.getCode());
        // CAS：只从"读到的状态"流转，避免把并发写入的 SUCCESS 覆盖成 FAIL
        refundBillMapper.update(updateRefundBill, Wrappers.lambdaUpdate(RefundBill.class)
                .eq(RefundBill::getOutOrderNo, refundBill.getOutOrderNo())
                .eq(RefundBill::getId, refundBill.getId())
                .eq(RefundBill::getRefundStatus, refundBill.getRefundStatus()));
        BusinessMetrics.increment(meterRegistry, Metrics.PAY_REFUND_CHECK_TOTAL,
                Metrics.RESULT, Metrics.RESULT_FAIL);
    }

    /**
     * 0 态（受理待确认）退款单超过 {@link #ACCEPT_ALERT_MINUTES} 仍未收敛到成功时发陈旧告警。
     * 放在 unknown / processing 早返回之前统一检查，避免长期抖动或卡在处理中时漏报。
     */
    private void alertIfStaleAccepted(RefundBill refundBill, RefundResult refundResult) {
        boolean accepted = Objects.equals(refundBill.getRefundStatus(), RefundStatus.REFUND_ACCEPT.getCode());
        long pendingMinutes = Objects.isNull(refundBill.getCreateTime())
                ? 0L : (DateUtils.now().getTime() - refundBill.getCreateTime().getTime()) / 60000L;
        if (accepted && pendingMinutes >= ACCEPT_ALERT_MINUTES) {
            // 钱可能已经退出去了、渠道却一直不给结果：这是必须叫人的信号，
            // 以前只有一行 log.error（会被日志轮转掉），Prometheus 里也没有对应规则。
            BusinessMetrics.increment(meterRegistry, Metrics.PAY_REFUND_CHECK_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_STALE);
            log.error("退款受理后 {} 分钟仍未确认，转人工核对 refundBillId : {} outRefundNo : {} message : {}",
                    pendingMinutes, refundBill.getId(), refundBill.getOutRefundNo(), refundResult.getMessage());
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