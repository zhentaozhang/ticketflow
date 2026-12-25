package com.ticketflow.order.exception;

import com.ticketflow.exception.BaseException;
import com.ticketflow.exception.TicketFlowFrameException;
import lombok.Getter;

/**
 * 确定性业务失败：重试多少次结果都一样（座位已售、订单不存在、库存不足……）。
 * <p>
 * 与 {@link TicketFlowFrameException} 的区别在于用途：后者是通用业务异常，既可能承载
 * "座位不是未售"这种确定性失败，也可能承载 "分布式锁没拿到"/"缓存未就绪"这种瞬时失败。
 * Kafka 错误处理器如果按异常大类一刀切，就会把瞬时故障也当成终态丢弃。
 * <p>
 * 因此建单消费者在 {@code createMq} 里按业务码分类：只有确定性失败才包装成本异常，
 * 由错误处理器直接进 DISCARD_ORDER；其余异常继续抛原类型，走退避重试。
 */
@Getter
public final class NonRetryableOrderException extends BaseException {

    private final Integer code;

    public NonRetryableOrderException(Integer code, String message) {
        super(message);
        this.code = code;
    }

    public NonRetryableOrderException(Integer code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }
}
