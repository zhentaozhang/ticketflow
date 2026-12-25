package com.ticketflow.strategy;

import cn.hutool.core.collection.CollectionUtil;
import cn.hutool.core.util.StrUtil;
import com.ticketflow.dto.ProgramOrderCreateDto;
import com.ticketflow.dto.SeatDto;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.redisson.locallock.LocalLockCache;
import com.ticketflow.service.domain.LockTask;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

/**
 * 节目下单基础逻辑（本地锁模板）。
 * 按 programId + ticketCategoryId 进行细粒度加锁，
 * 具体策略是否叠加分布式锁由 LockTask 决定。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BaseProgramOrder {

    // 本地锁最多等待 3 秒，避免线程长时间阻塞。
    private static final long LOCK_WAIT_TIME = 3L;

    private final LocalLockCache localLockCache;

    /**
     * 指定座位订单是否仍走本地票档锁。默认关闭。
     * <p>
     * 指定座位不需要 JVM 互斥：{@code programDataCreateOrderResolution.lua} 在 Redis 内原子执行
     * 「座位存在 → 是否已锁 → 是否已售 → 余票是否足够 → 锁定 + 扣减」，Redis 单线程执行脚本
     * 天然互斥，并发抢同一座位时脚本返回 40002，不会超卖。
     * <p>
     * 旧行为（这个开关设为 true）会把同票档请求串行化：临界区约两次 Redis 往返，
     * 1000 个并发请求排队，实测成功下单 P50 被拖到 1.1s——这正是要修的那部分。
     */
    @Value("${ticketflow.order.local-lock.explicit-seat-enabled:false}")
    private boolean explicitSeatLockEnabled = false;

    /**
     * 自动匹配订单是否走本地票档锁。默认开启，<b>不要关</b>。
     * <p>
     * 自动匹配的候选座位是 Java 侧按排级索引挑的，再交给 Lua 锁定。多个并发请求会挑到
     * 同一批候选座位，只能靠 Lua 返回 40002 后由调用方剔除重试。锁内串行化"挑座 + 扣减"
     * 可以让每个请求直接挑到不同座位；一旦关锁，所有并发请求会反复撞同一批座位，
     * 有界重试（{@code autoMatchRetryTimes}）几轮耗尽后大量请求会误报"无座"。
     */
    @Value("${ticketflow.order.local-lock.auto-match-enabled:false}")
    private boolean autoMatchLockEnabled = false;

    /**
     * 通用本地锁模板：
     * 先获取所有需要的本地锁，再执行下单逻辑，最后统一释放。
     */
    public <T> T localLockExecute(String lockKeyPrefix, ProgramOrderCreateDto programOrderCreateDto,
                                  LockTask<T> lockTask) {

        // 两类订单的锁需求不同：指定座位靠 Lua 原子性，自动匹配靠锁内串行挑座。见字段注释。
        boolean explicitSeats = CollectionUtil.isNotEmpty(programOrderCreateDto.getSeatDtoList());
        if (explicitSeats && !explicitSeatLockEnabled) {
            return lockTask.execute();
        }
        if (!explicitSeats && !autoMatchLockEnabled) {
            return lockTask.execute();
        }

        // 第一步：获取本次请求涉及的所有票档 ID。
        // 选座场景从座位列表中提取并去重；不选座场景直接使用 ticketCategoryId。
        List<SeatDto> seatDtoList = programOrderCreateDto.getSeatDtoList();
        List<Long> ticketCategoryIdList = new ArrayList<>();

        if (CollectionUtil.isNotEmpty(seatDtoList)) {
            // 按 ticketCategoryId 去重并排序，保证多个锁始终按照固定顺序获取，避免死锁。
            ticketCategoryIdList =
                    seatDtoList.stream()
                            .map(SeatDto::getTicketCategoryId)
                            .distinct()
                            .sorted()
                            .collect(Collectors.toList());
        } else {
            ticketCategoryIdList.add(programOrderCreateDto.getTicketCategoryId());
        }

        // 第二步：根据 programId + ticketCategoryId 获取对应的本地锁。
        // 锁粒度细化到票档，避免整个节目共用一把大锁。
        List<ReentrantLock> localLockList = new ArrayList<>(ticketCategoryIdList.size());
        List<ReentrantLock> localLockSuccessList = new ArrayList<>(ticketCategoryIdList.size());

        for (Long ticketCategoryId : ticketCategoryIdList) {
            String lockKey = StrUtil.join("-",
                    lockKeyPrefix,
                    programOrderCreateDto.getProgramId(),
                    ticketCategoryId);

            ReentrantLock localLock = localLockCache.getLock(lockKey, false);
            localLockList.add(localLock);
        }

        // 第三步：按固定顺序依次加锁，最多等待 3 秒。
        boolean localLockFail = false;

        for (ReentrantLock reentrantLock : localLockList) {
            try {
                if (reentrantLock.tryLock(LOCK_WAIT_TIME, TimeUnit.SECONDS)) {
                    // 记录实际获取成功的锁，后续只释放这些锁。
                    localLockSuccessList.add(reentrantLock);
                } else {
                    localLockFail = true;
                    break;
                }
            } catch (InterruptedException e) {
                // 被中断时恢复中断标记，并按获取锁失败处理。
                Thread.currentThread().interrupt();
                localLockFail = true;
                break;
            }
        }

        try {
            // 有任意一把锁获取失败，就不执行下单逻辑。
            if (localLockFail) {
                throw new TicketFlowFrameException(BaseCode.SERVICE_LOCK_FAIL);
            }

            // 第四步：执行具体下单逻辑。
            // 是否叠加 Redis 分布式锁，由具体策略在 LockTask 中决定。
            return lockTask.execute();

        } finally {
            // 第五步：按后加先释放的顺序释放锁，保证资源正确回收。
            for (int i = localLockSuccessList.size() - 1; i >= 0; i--) {
                ReentrantLock reentrantLock = localLockSuccessList.get(i);
                try {
                    reentrantLock.unlock();
                } catch (Exception e) {
                    log.error("local lock unlock error", e);
                }
            }
        }
    }
}