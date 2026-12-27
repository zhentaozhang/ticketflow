package com.ticketflow.program.strategy;

import cn.hutool.core.collection.CollectionUtil;
import cn.hutool.core.util.StrUtil;
import com.ticketflow.program.dto.ProgramOrderCreateDto;
import com.ticketflow.contract.dto.SeatDto;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.redisson.lock.LocalLockCache;
import com.ticketflow.program.domain.LockedAction;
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
 * 订单本地锁模板。
 * 按 programId + ticketCategoryId 进行细粒度加锁，
 * 具体策略是否叠加分布式锁由 LockedAction 决定。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderLocalLockTemplate {

    // 本地锁最多等待 3 秒，避免线程长时间阻塞。
    private static final long LOCK_WAIT_TIME = 3L;

    private final LocalLockCache localLockCache;

    /**
     * 指定座位订单是否走本地票档锁。默认关闭。
     * <p>
     * 指定座位不需要 JVM 互斥：{@code programDataCreateOrderResolution.lua} 在 Redis 内原子执行
     * 「座位存在 → 是否已锁 → 是否已售 → 余票是否足够 → 锁定 + 扣减」，并发抢同一座位时
     * 由脚本返回 SEAT_LOCK / SEAT_SOLD，不会超卖。
     * <p>
     * 开启后同票档请求串行化：临界区约两次 Redis 往返，1000 并发下实测成功下单 P50 约 1.1s。
     */
    @Value("${ticketflow.order.local-lock.explicit-seat-enabled:false}")
    private boolean explicitSeatLockEnabled = false;

    /**
     * 自动匹配订单是否走本地票档锁。默认关闭。
     * <p>
     * 自动配座由 Lua 扫描 avail_bm 连续段完成；并发请求可能挑中同一批座位，
     * 此时 Lua 返回 SEAT_OCCUPY。开启后锁内串行化「挑座 + 扣减」，让同票档请求
     * 依次挑到不同座位；关闭时完全依赖 Lua 原子性与调用方处理冲突。
     */
    @Value("${ticketflow.order.local-lock.auto-match-enabled:false}")
    private boolean autoMatchLockEnabled = false;

    /**
     * 通用本地锁模板：
     * 先获取所有需要的本地锁，再执行下单逻辑，最后统一释放。
     * @throws TicketFlowFrameException 本地锁获取失败（{@code SERVICE_LOCK_FAIL}）
     */
    public <T> T executeWithLocalLock(String lockKeyPrefix, ProgramOrderCreateDto programOrderCreateDto,
                                  LockedAction<T> lockTask) {

        // 两类订单的本地锁都由开关控制（默认关闭）；指定座位靠 Lua 原子性，自动匹配开启时靠锁内串行挑座。见字段注释。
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
            // 是否叠加 Redis 分布式锁，由具体策略在 LockedAction 中决定。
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