package com.ticketflow.program.messaging.outbound;


import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.ticketflow.core.SpringUtil;
import com.ticketflow.mq.callback.FailureCallback;
import com.ticketflow.mq.callback.SuccessCallback;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Kafka 异步订单创建生产者。
 * V2 策略使用的消息通道——ProgramOrderV2Strategy 调用 createNewAsyncAfterLock()
 * 发送到此 Kafka topic，由消费端异步处理订单持久化。
 * <p>
 * 两个 sendMessage 重载只在「有没有分区 key」上不同，发送与回调绑定共用 {@link #doSend}，
 * 避免两处各写一份 try/catch + whenComplete、改其中一处（如重试策略）漏掉另一处。
 * <p>
 * 支持异步回调（SuccessCallback / FailureCallback）用于记录消息发送日志
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CreateOrderSend {

    private final KafkaTemplate<String, String> kafkaTemplate;
    @Value("${spring.kafka.topic:default}")
    private String topic;

    /**
     * 异步发送订单创建消息到 Kafka（指定 messageKey 进行分区路由）。
     *
     * @param key             消息 Key（如订单号，保证同一订单路由到同一分区有序处理）
     * @param message         JSON 格式的订单消息体
     * @param successCallback 发送成功回调（记录发送日志等）
     * @param failureCallback 发送失败回调（记录异常和重试）
     */
    public void sendMessage(String key, String message, SuccessCallback<SendResult<String, String>> successCallback,
                            FailureCallback failureCallback) {
        if (log.isDebugEnabled()) {
            log.debug("创建订单kafka发送消息 key : {} 消息体 : {}", key, message);
        }
        doSend(() -> kafkaTemplate.send(SpringUtil.getPrefixDistinctionName() + "-" + topic, key, message),
                successCallback, failureCallback);
    }

    /**
     * 异步发送订单创建消息到 Kafka。
     * 自动从消息体中提取 orderNumber 作为 Kafka Message Key，若无则使用默认发送。
     *
     * @param message         JSON 格式的订单消息体
     * @param successCallback 发送成功回调（记录发送日志等）
     * @param failureCallback 发送失败回调（记录异常和重试）
     */
    public void sendMessage(String message, SuccessCallback<SendResult<String, String>> successCallback,
                            FailureCallback failureCallback) {
        String key = null;
        try {
            JSONObject jsonObject = JSON.parseObject(message);
            if (jsonObject != null && jsonObject.containsKey("orderNumber")) {
                key = jsonObject.getString("orderNumber");
            }
        } catch (Exception ignored) {
            // 消息体不是合法 JSON 时按无 key 发送：Kafka 侧仍能投递，问题由消费端暴露
        }
        if (key != null) {
            sendMessage(key, message, successCallback, failureCallback);
            return;
        }
        if (log.isDebugEnabled()) {
            log.debug("创建订单kafka发送消息 消息体 : {}", message);
        }
        doSend(() -> kafkaTemplate.send(SpringUtil.getPrefixDistinctionName() + "-" + topic, message),
                successCallback, failureCallback);
    }

    /**
     * 唯一的发送 + 回调绑定点。
     * <p>
     * KafkaTemplate#send 的契约是「返回一个非 null 的 future，失败通过 future 完成」，
     * 因此不再对返回值判空：真的拿到 null 只可能来自被 mock 或被替换的实现，
     * 那种情况下面的 catch(Throwable) 已经能兜住。
     */
    private void doSend(Supplier<CompletableFuture<SendResult<String, String>>> sender,
                        SuccessCallback<SendResult<String, String>> successCallback,
                        FailureCallback failureCallback) {
        try {
            CompletableFuture<SendResult<String, String>> completableFuture = sender.get();
            completableFuture.whenComplete((result, ex) -> {
                if (Objects.isNull(ex)) {
                    successCallback.onSuccess(result);
                } else {
                    failureCallback.onFailure(ex);
                }
            });
        } catch (Throwable t) {
            failureCallback.onFailure(t);
        }
    }
}
