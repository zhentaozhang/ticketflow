package com.ticketflow.messaging.inbound;

import com.alibaba.fastjson.JSON;
import com.ticketflow.client.MessageRecordClient;
import com.ticketflow.common.ApiResponse;
import com.ticketflow.redisson.core.ConsumerTask;
import com.ticketflow.core.SpringUtil;
import com.ticketflow.dto.InsertMessageConsumerRecordDto;
import com.ticketflow.dto.MessageIdDto;
import com.ticketflow.dto.OrderCancelDto;
import com.ticketflow.dto.UpdateMessageConsumerRecordDto;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.MessageConsumerStatus;
import com.ticketflow.enums.MessageType;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.dto.DelayOrderCancelMessageDto;
import com.ticketflow.service.OrderService;
import com.ticketflow.util.DateUtils;
import com.ticketflow.util.StringUtil;
import com.ticketflow.vo.MessageConsumerRecordVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Objects;

import static com.ticketflow.constant.ProgramOrderConstant.DELAY_ORDER_CANCEL_TOPIC;

/**
 * 延迟队列消费者：超时未支付订单自动取消。
 * 订单创建时 DelayOrderCancelSend 推送延迟消息 → 此消费者在超时后消费 →
 * 检查订单支付状态 → 未支付则调用 OrderService.cancel() 取消。
 * <p>
 * 幂等保障：先通过 MessageRecordClient 查询消息消费记录，
 * 已消费的不再重复处理
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DelayOrderCancelConsumer implements ConsumerTask {

    private final OrderService orderService;
    private final MessageRecordClient messageRecordClient;

    @Override
    public void execute(String content) {
        log.info("延迟订单取消消息进行消费 content : {}", content);
        if (StringUtil.isEmpty(content)) {
            // 不能直接 return：框架把「正常返回」当消费成功，这条消息就此消失。
            // 抛异常才会走框架的重试→死信，至少留下可查的痕迹。
            throw new TicketFlowFrameException("延迟队列消息内容为空，无法解析订单号");
        }
        DelayOrderCancelMessageDto delayOrderCancelMessageDto = JSON.parseObject(content, DelayOrderCancelMessageDto.class);

        Long messageTraceId = delayOrderCancelMessageDto.getMessageTraceId();
        Long messageId = delayOrderCancelMessageDto.getMessageId();
        Long programId = delayOrderCancelMessageDto.getProgramId();
        Long orderNumber = delayOrderCancelMessageDto.getOrderNumber();

        // 幂等检查：通过 MessageRecordClient 查询消息消费记录 → 已成功消费则跳过
        MessageIdDto messageIdDto = new MessageIdDto();
        messageIdDto.setMessageId(messageId);
        MessageConsumerRecordVo existMessageConsumerRecordVo = null;
        try {
            ApiResponse<MessageConsumerRecordVo> apiResponse = messageRecordClient.getMessageConsumerByMessageId(messageIdDto);
            if (!apiResponse.getCode().equals(BaseCode.SUCCESS.getCode())) {
                log.error("查询消息消费记录失败 messageId : {}", messageId);
            } else {
                existMessageConsumerRecordVo = apiResponse.getData();
            }
        } catch (Exception e) {
            // api-data 故障时不阻断取消：cancel 为本地事务+Redis，重复消费安全由幂等注解保障
            log.error("查询消息消费记录异常 messageId : {}", messageId, e);
        }

        if (Objects.nonNull(existMessageConsumerRecordVo) &&
                existMessageConsumerRecordVo.getMessageConsumerStatus().equals(MessageConsumerStatus.CONSUMER_SUCCESS.getCode())) {
            return;
        }

        // 核心改造：优先执行核心关单逻辑，确保库存/座位释放不被下游存证 RPC 阻塞
        Integer consumerStatus = null;
        String consumerException = null;
        try {
            OrderCancelDto orderCancelDto = new OrderCancelDto();
            orderCancelDto.setOrderNumber(orderNumber);
            boolean cancel = orderService.cancel(orderCancelDto);
            if (cancel) {
                log.info("延迟订单取消成功 orderCancelDto : {}", content);
                consumerStatus = MessageConsumerStatus.CONSUMER_SUCCESS.getCode();
            } else {
                log.error("延迟订单取消失败 orderCancelDto : {}", content);
                consumerStatus = MessageConsumerStatus.CONSUMER_FAIL.getCode();
                consumerException = "订单取消失败";
            }
        } catch (TicketFlowFrameException e) {
            // 只有"订单已处于终态 / 已被并发流程改掉 / 订单根本不存在"才视为消费成功；
            // 其余业务失败（状态不允许取消等）应标记失败保留重试，
            // 否则一次瞬时失败就被永久吞掉、订单再也不会被取消。
            if (isTerminalOrderState(e.getCode())) {
                consumerStatus = MessageConsumerStatus.CONSUMER_SUCCESS.getCode();
            } else {
                log.warn("延迟订单取消业务失败，保留重试 orderNumber : {} code : {}", orderNumber, e.getCode());
                consumerStatus = MessageConsumerStatus.CONSUMER_FAIL.getCode();
                consumerException = e.getMessage();
            }
        } catch (Exception e) {
            log.error("延迟订单取消系统异常 orderNumber : {}", orderNumber, e);
            consumerStatus = MessageConsumerStatus.CONSUMER_FAIL.getCode();
            consumerException = e.getMessage();
        }

        // 存证记录尽力而为更新，不阻断核心主流程
        recordConsumerResult(existMessageConsumerRecordVo, messageId, messageTraceId, programId, content, consumerStatus, consumerException);

        // 交给框架重试：DelayConsumerQueue 只有「抛出异常」才会按退避重投，超过 maxRetry 才进死信。
        // 失败必须抛出去：若吞在这里，框架永远认为消费成功 → maxRetry 与死信对取消链路完全不生效，
        // 一次瞬时故障（DB 抖动、api-data 不可用）就让订单再也不会被自动取消。
        if (Objects.equals(consumerStatus, MessageConsumerStatus.CONSUMER_FAIL.getCode())) {
            throw new TicketFlowFrameException(StringUtil.isEmpty(consumerException) ? "延迟订单取消失败" : consumerException);
        }
    }

    private void recordConsumerResult(MessageConsumerRecordVo existMessageConsumerRecordVo,
                                      Long messageId, Long messageTraceId, Long programId,
                                      String content, Integer consumerStatus, String consumerException) {
        Long messageConsumerRecordId = null;
        Integer messageConsumerCount = null;
        // 首次消费 → 创建消费记录；重试 → 复用已有记录，消费次数+1
        if (Objects.isNull(existMessageConsumerRecordVo)) {
            InsertMessageConsumerRecordDto insertMessageConsumerRecordDto = new InsertMessageConsumerRecordDto();
            insertMessageConsumerRecordDto.setMessageId(messageId);
            insertMessageConsumerRecordDto.setMessageTraceId(messageTraceId);
            insertMessageConsumerRecordDto.setMessageType(MessageType.DELAY_ORDER_CANCEL.getCode());
            insertMessageConsumerRecordDto.setMessageBusinessesId(programId);
            insertMessageConsumerRecordDto.setMessageTopic(SpringUtil.getPrefixDistinctionName() + "-" + DELAY_ORDER_CANCEL_TOPIC);
            insertMessageConsumerRecordDto.setMessageContent(content);
            try {
                ApiResponse<MessageConsumerRecordVo> insertApiResponse = messageRecordClient.insertMessageConsumerRecord(insertMessageConsumerRecordDto);
                if (insertApiResponse == null || !insertApiResponse.getCode().equals(BaseCode.SUCCESS.getCode())) {
                    log.error("添加消息消费记录失败 insertMessageConsumerRecordDto : {}", JSON.toJSONString(insertMessageConsumerRecordDto));
                } else {
                    MessageConsumerRecordVo saveMessageConsumerRecordVo = insertApiResponse.getData();
                    if (saveMessageConsumerRecordVo != null) {
                        messageConsumerRecordId = saveMessageConsumerRecordVo.getId();
                        messageConsumerCount = saveMessageConsumerRecordVo.getMessageConsumerCount();
                    }
                }
            } catch (Exception e) {
                // api-data 故障时不阻断取消：消费记录缺失时由消息对账层重投，cancel 幂等保证安全
                log.error("添加消息消费记录异常 insertMessageConsumerRecordDto : {}", JSON.toJSONString(insertMessageConsumerRecordDto), e);
            }
        } else {
            messageConsumerRecordId = existMessageConsumerRecordVo.getId();
            messageConsumerCount = existMessageConsumerRecordVo.getMessageConsumerCount() + 1;
        }

        if (Objects.nonNull(messageConsumerRecordId)) {
            UpdateMessageConsumerRecordDto updateMessageConsumerRecordDto = new UpdateMessageConsumerRecordDto();
            updateMessageConsumerRecordDto.setId(messageConsumerRecordId);
            updateMessageConsumerRecordDto.setMessageConsumerCount(messageConsumerCount);
            updateMessageConsumerRecordDto.setConsumerTime(DateUtils.now());
            updateMessageConsumerRecordDto.setMessageConsumerStatus(consumerStatus);
            updateMessageConsumerRecordDto.setMessageConsumerException(consumerException);
            try {
                messageRecordClient.updateMessageConsumerRecord(updateMessageConsumerRecordDto);
            } catch (Exception e) {
                log.error("更新消息消费记录失败 id : {}", updateMessageConsumerRecordDto.getId(), e);
            }
        }
    }

    /**
     * 订单已处于终态 / 已被并发流程改掉的错误码：这类失败重试也无意义，按消费成功处理。
     * <p>
     * 另含 {@link BaseCode#ORDER_NOT_EXIST}：延迟取消消息对应的订单压根没落库
     * （下单请求被 60s 丢弃闸挡掉、或 Kafka 建单最终失败并已回滚座位）。
     * 这类订单在 16 张物理表里确实是 0 行，重投多少次都查不到；
     * 若当成可重试的瞬时失败，三次退避会全部撞在连接池排队上，
     * 把连接池超时放大成死信洪峰。
     * <p>
     * 「订单只是还没落库」的情况由第二轨兜底：{@code UnpaidOrderCancelTask}
     * 每 5 分钟扫一遍超过 3 分钟仍未支付的订单逐笔关单，与延迟队列共用同一超时口径。
     * 所以这里放弃重试不会让订单永远停在未支付。
     * <p>
     * 其余业务失败（状态不允许取消等）仍保留重试。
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