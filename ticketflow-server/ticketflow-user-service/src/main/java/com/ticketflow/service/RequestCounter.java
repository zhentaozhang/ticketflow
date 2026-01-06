package com.ticketflow.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 每秒请求数限流计数器（JVM 本地，无锁 CAS + 固定时间窗口）。
 * 1 秒时间窗口内超过阈值的所有请求均返回 true（触发验证码），
 * 直至下一个 1 秒窗口到来才重置计数，避免"超限即清零"把突发流量放行。
 */
@Slf4j
@Component
public class RequestCounter {

    private static final long WINDOW_MILLIS = 1000L;

    // 当前时间窗口内已统计的请求数
    private final AtomicInteger count = new AtomicInteger(0);

    // 上一次重置计数器的时间戳（毫秒）
    private final AtomicLong lastResetTime = new AtomicLong(System.currentTimeMillis());

    // 从配置文件读取：每秒最大请求数，默认 1000
    @Value("${request_count_threshold:1000}")
    private int maxRequestsPerSecond = 1000;

    /**
     * 判断本次请求是否超限（true=超限）。
     */
    public boolean onRequest() {
        long currentTime = System.currentTimeMillis();
        long windowStart = lastResetTime.get();

        // ① 如果距离当前窗口起点已满 1 秒，CAS 推进窗口并重置计数
        if (currentTime - windowStart >= WINDOW_MILLIS) {
            if (lastResetTime.compareAndSet(windowStart, currentTime)) {
                count.set(0);
            }
        }

        // ② 计数器加 1，本窗口内只要超过阈值就持续返回 true（不提前清零）
        int currentCount = count.incrementAndGet();
        if (currentCount > maxRequestsPerSecond) {
            if (currentCount == maxRequestsPerSecond + 1) {
                log.warn("请求超过每秒{}次限制", maxRequestsPerSecond);
            }
            return true;
        }
        return false;
    }
}
