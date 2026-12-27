package com.ticketflow.gateway.ratelimit;

import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import io.micrometer.core.instrument.MeterRegistry;

import java.util.concurrent.Semaphore;

/**
 * 自适应信号量限流器，为 Gateway 入口提供粗粒度熔断。
 * 基于 Semaphore（非公平），非阻塞 tryAcquire：许可证耗尽时立即抛出
 * OPERATION_IS_TOO_FREQUENT，不排队等待。
 *
 * 位置：filter() 最外层，优先于身份验证和业务限流。
 * 说明：运行在 WebFlux 事件循环上，必须避免阻塞（原 tryAcquire(1, SECONDS)
 * 会在许可耗尽时阻塞事件循环最多 1 秒）。
 */
public class RateLimiter {

    /** 网关限流拒绝总数监控指标，tags: type */
    private static final String RATELIMIT_REJECTED_TOTAL = "ticketflow_gateway_ratelimit_rejected_total";

    private final Semaphore semaphore;
    private final MeterRegistry meterRegistry;
    
    public RateLimiter(int maxPermitsPerSecond) {
        this(maxPermitsPerSecond, null);
    }

    public RateLimiter(int maxPermitsPerSecond, MeterRegistry meterRegistry) {
        this.semaphore = new Semaphore(maxPermitsPerSecond);
        this.meterRegistry = meterRegistry;
    }
    
    /**
     * 非阻塞获取许可；耗尽时立即抛 {@code OPERATION_IS_TOO_FREQUENT} 并计数。
     * @throws TicketFlowFrameException 许可耗尽（{@code OPERATION_IS_TOO_FREQUENT_PLEASE_TRY_AGAIN_LATER}）
     */
    public void acquire() {
        if (!semaphore.tryAcquire()) {
            if (meterRegistry != null) {
                meterRegistry.counter(RATELIMIT_REJECTED_TOTAL, "type", "semaphore").increment();
            }
            throw new TicketFlowFrameException(BaseCode.OPERATION_IS_TOO_FREQUENT_PLEASE_TRY_AGAIN_LATER);
        }
    }

    /**
     * 释放许可，与 {@link #acquire()} 配对调用（含链路异常场景）。
     */
    public void release() {
        semaphore.release();
    }
}
