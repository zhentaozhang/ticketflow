package com.ticketflow.order.schedule;

import com.ticketflow.constant.DistributedLockConstants;
import com.ticketflow.order.service.waitlist.WaitlistService;
import com.ticketflow.redisson.lock.LockType;
import com.ticketflow.redisson.util.ServiceLockTool;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 候补过期任务：把超时未兑现的候补单置为已过期并从暗池队列摘除。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WaitlistExpireTask {

    private final WaitlistService waitlistService;
    private final ServiceLockTool serviceLockTool;

    @Scheduled(cron = "35 0/1 * * * ? ")
    public void expire() {
        RLock lock = serviceLockTool.getLock(LockType.Reentrant,
                DistributedLockConstants.WAITLIST_EXPIRE_TASK_LOCK, new String[]{"global"});
        boolean locked = false;
        try {
            locked = lock.tryLock();
            if (!locked) {
                return;
            }
            int count = waitlistService.expireDueOrders();
            if (count > 0) {
                log.info("候补过期任务处理 {} 笔", count);
            }
        } catch (Exception e) {
            log.warn("候补过期任务异常", e);
        } finally {
            if (locked) {
                try {
                    lock.unlock();
                } catch (Exception e) {
                    log.warn("释放候补过期任务锁失败", e);
                }
            }
        }
    }
}
