package com.ticketflow.order.messaging.inbound;

import com.alibaba.fastjson.JSON;
import com.ticketflow.core.SpringUtil;
import com.ticketflow.contract.dto.DelayOrderCancelMessageDto;
import com.ticketflow.order.dto.OrderCancelDto;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.redisson.delayqueue.ConsumerTask;
import com.ticketflow.order.service.order.OrderService;
import com.ticketflow.util.StringUtil;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Objects;

import static com.ticketflow.constant.OrderCancelConstant.DELAY_ORDER_CANCEL_TOPIC;

/**
 * 延迟队列消费者：超时未支付订单自动取消。
 * 订单创建时 DelayOrderCancelSend 推送延迟消息 → 此消费者在超时后消费 →
 * 调用 OrderService.cancel() 取消；幂等由 StateMachine 状态 CAS 保证。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DelayOrderCancelConsumer implements ConsumerTask {

    private final OrderService orderService;
    private final MeterRegistry meterRegistry;

    @Override
    public void execute(String content) {
        log.info("延迟订单取消消息进行消费 content : {}", content);
        if (StringUtil.isEmpty(content)) {
            // 不能直接 return：框架把「正常返回」当消费成功，这条消息就此消失。
            // 抛异常才会走框架的重试→死信，至少留下可查的痕迹。
            throw new TicketFlowFrameException(BaseCode.MESSAGE_CONTENT_INVALID);
        }
        DelayOrderCancelMessageDto delayOrderCancelMessageDto = JSON.parseObject(content, DelayOrderCancelMessageDto.class);
        Long orderNumber = delayOrderCancelMessageDto.getOrderNumber();

        String errorMessage = null;
        try {
            OrderCancelDto orderCancelDto = new OrderCancelDto();
            orderCancelDto.setOrderNumber(orderNumber);
            boolean cancelled = orderService.cancel(orderCancelDto);
            if (cancelled) {
                log.info("延迟订单取消成功 orderCancelDto : {}", content);
                BusinessMetrics.increment(meterRegistry, Metrics.DELAY_ORDER_CANCEL_CONSUME_TOTAL,
                        Metrics.RESULT, Metrics.RESULT_CANCELLED);
                return;
            }
            log.error("延迟订单取消失败 orderCancelDto : {}", content);
            errorMessage = "订单取消失败";
        } catch (TicketFlowFrameException e) {
            // 只有"订单已处于终态 / 已被并发流程改掉 / 订单根本不存在"才视为消费成功；
            // 其余业务失败（状态不允许取消等）应保留重试，否则一次瞬时失败就被永久吞掉。
            if (isTerminalOrderState(e.getCode())) {
                BusinessMetrics.increment(meterRegistry, Metrics.DELAY_ORDER_CANCEL_CONSUME_TOTAL,
                        Metrics.RESULT, Metrics.RESULT_NOOP);
                return;
            }
            log.warn("延迟订单取消业务失败，保留重试 orderNumber : {} code : {}", orderNumber, e.getCode());
            errorMessage = e.getMessage();
        } catch (Exception e) {
            log.error("延迟订单取消系统异常 orderNumber : {}", orderNumber, e);
            errorMessage = e.getMessage();
        }

        BusinessMetrics.increment(meterRegistry, Metrics.DELAY_ORDER_CANCEL_CONSUME_TOTAL,
                Metrics.RESULT, Metrics.RESULT_ERROR);
        // 交给框架重试：DelayConsumerQueue 只有「抛出异常」才会按退避重投，超过 maxRetry 才进死信。
        throw new TicketFlowFrameException(StringUtil.isEmpty(errorMessage) ? "延迟订单取消失败" : errorMessage);
    }

    /**
     * 订单已处于终态 / 已被并发流程改掉的错误码：这类失败重试也无意义，按消费成功处理。
     * <p>
     * 另含 {@link BaseCode#ORDER_NOT_EXIST}：延迟取消消息对应的订单压根没落库
     * （下单请求被 60s 丢弃闸挡掉、或 Kafka 建单最终失败并已回滚座位）。
     * <p>
     * 「订单只是还没落库」的情况由第二轨兜底：{@code UnpaidOrderCancelTask}
     * 每 5 分钟扫一遍超过 3 分钟仍未支付的订单逐笔关单，与延迟队列共用同一超时口径。
     */
    private boolean isTerminalOrderState(Integer code) {
        return Objects.equals(code, BaseCode.ORDER_CANCEL.getCode())
                || Objects.equals(code, BaseCode.ORDER_PAY.getCode())
                || Objects.equals(code, BaseCode.ORDER_REFUND.getCode())
                || Objects.equals(code, BaseCode.ORDER_NOT_EXIST.getCode())
                || Objects.equals(code, BaseCode.ORDER_STATUS_CHANGED.getCode());
    }

    @Override
    public String topic() {
        return SpringUtil.getPrefixDistinctionName() + "-" + DELAY_ORDER_CANCEL_TOPIC;
    }
}
