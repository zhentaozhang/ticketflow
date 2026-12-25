package com.ticketflow.order.schedule;

import com.ticketflow.order.service.waitlist.WaitlistOrderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 候补过期任务：把超时未兑现的候补单置为已过期并从暗池队列摘除。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WaitlistExpireTask {

    private final WaitlistOrderService waitlistOrderService;

    @Scheduled(cron = "35 0/1 * * * ? ")
    public void expire() {
        int count = waitlistOrderService.expireDueOrders();
        if (count > 0) {
            log.info("候补过期任务处理 {} 笔", count);
        }
    }
}
