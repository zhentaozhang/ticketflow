package com.ticketflow.program.messaging.outbound;

import com.alibaba.fastjson.JSON;
import com.ticketflow.core.SpringUtil;
import com.ticketflow.program.dto.DelayOrderCancelDto;
import com.ticketflow.contract.dto.DelayOrderCancelMessageDto;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.redisson.context.DelayQueueContext;
import com.ticketflow.idgenerator.UidGenerator;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import static com.ticketflow.constant.ProgramOrderConstant.DELAY_ORDER_CANCEL_TIME;
import static com.ticketflow.constant.ProgramOrderConstant.DELAY_ORDER_CANCEL_TIME_UNIT;
import static com.ticketflow.constant.ProgramOrderConstant.DELAY_ORDER_CANCEL_TOPIC;

/**
 * 延迟订单取消消息发送器。
 * 订单创建成功后发送延迟取消消息，到期后触发订单自动取消；
 * 投递失败由 UnpaidOrderCancelTask 定时兜底关单，不阻塞下单主流程。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DelayOrderCancelSend {

    private final UidGenerator uidGenerator;
    private final DelayQueueContext delayQueueContext;
    private final MeterRegistry meterRegistry;
    // 控制是否开启订单延迟取消。默认开启，保障超时未支付订单及库存可自动释放
    @Value("${delay.order.cancel:true}")
    private Boolean delayOrderCancel;
    /**
     * 订单未支付自动取消的时长（分钟），默认与 ProgramOrderConstant.DELAY_ORDER_CANCEL_TIME 一致。
     * <p>
     * 压测档放大到 30 分钟：否则每单落库 2 分钟后都会生成一条取消任务，250 rps 下取消流水线
     * 与建单抢同一批 DB 连接（实测池超时全部来自取消消费者）。生产保持默认 2 分钟。
     */
    @Value("${ticketflow.order.cancel-delay-minutes:2}")
    private long cancelDelayMinutes = DELAY_ORDER_CANCEL_TIME;

    /**
     * 发送延迟订单取消消息。
     */
    public void sendMessage(DelayOrderCancelDto delayOrderCancelDto) {
        if (!delayOrderCancel) {
            return;
        }
        try {
            pushDelayQueue(buildMessageModule(delayOrderCancelDto));
            BusinessMetrics.increment(meterRegistry, Metrics.DELAY_ORDER_CANCEL_SEND_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_SUCCESS);
        } catch (Exception e) {
            log.warn("延迟订单取消消息投递失败，将由 UnpaidOrderCancelTask 定时任务兜底关单 orderNumber : {}",
                    delayOrderCancelDto.getOrderNumber(), e);
            BusinessMetrics.increment(meterRegistry, Metrics.DELAY_ORDER_CANCEL_SEND_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_FAIL);
        }
    }

    /** 构造延迟取消消息体。 */
    private DelayOrderCancelMessageDto buildMessageModule(DelayOrderCancelDto delayOrderCancelDto) {
        DelayOrderCancelMessageDto module = new DelayOrderCancelMessageDto();
        module.setMessageTraceId(uidGenerator.getUid());
        module.setMessageId(uidGenerator.getUid());
        module.setProgramId(delayOrderCancelDto.getProgramId());
        module.setOrderNumber(delayOrderCancelDto.getOrderNumber());
        return module;
    }

    /** 投递 Redisson 延迟队列。 */
    private void pushDelayQueue(DelayOrderCancelMessageDto module) {
        delayQueueContext.sendMessage(
                SpringUtil.getPrefixDistinctionName() + "-" + DELAY_ORDER_CANCEL_TOPIC,
                JSON.toJSONString(module),
                cancelDelayMinutes,
                DELAY_ORDER_CANCEL_TIME_UNIT);
    }
}
