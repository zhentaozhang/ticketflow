package com.ticketflow.core;

/**
 * 延迟队列消息转入死信时的通知回调。
 * <p>
 * 触发时机：单条消息消费抛异常并达到最大重试次数（默认 3 次），
 * 框架将其写入 {@code <topic>:dlq} 后立即调用本接口。
 */
@FunctionalInterface
public interface DeadLetterListener {

    /** 不做任何处理的默认实现（未注册监听器时使用）。 */
    DeadLetterListener NOOP = (topic, deadLetterTopic, content, size, cause) -> { };

    /**
     * 消息已写入死信队列。
     *
     * @param topic           原始延迟队列主题（含分区后缀）
     * @param deadLetterTopic 死信队列名（{@code <topic>:dlq}）
     * @param content         原始消息内容
     * @param size            写入后死信队列当前长度（=0 表示死信写入本身也失败了）
     * @param cause           最后一次消费失败的异常
     */
    void onDeadLetter(String topic, String deadLetterTopic, String content, int size, Throwable cause);
}
