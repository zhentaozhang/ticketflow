package com.ticketflow.order.service.handler;

import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.redisson.lock.LockType;
import com.ticketflow.redisson.lock.annotation.ServiceLock;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

import static com.ticketflow.constant.DistributedLockConstants.SEAT_LOCK;

/**
 * 座位数据删除 Handler。
 * 被 OrderReconciliationService 在后台重置节目数据时调用，清理位图与拓扑缓存。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SeatHandler {

    private final RedisCache redisCache;

    /**
     * 删除节目/票档维度的座位缓存：可售/已售位图、拓扑、密集下标、锁座归属与暗池位图。
     * <p>
     * 带写锁（SEAT_LOCK + programId + ticketCategoryId），供后台重置节目数据时调用。
     */
    @ServiceLock(lockType= LockType.Write,name = SEAT_LOCK,keys = {"#programId","#ticketCategoryId"})
    public void delRedisSeatData(Long programId,Long ticketCategoryId){
        List<RedisKeyBuild> keyList = new ArrayList<>();
        keyList.add(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_AVAIL_BITMAP, programId, ticketCategoryId));
        keyList.add(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_SOLD_BITMAP, programId, ticketCategoryId));
        keyList.add(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_TOPOLOGY, programId, ticketCategoryId));
        keyList.add(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_DENSE_INDEX, programId, ticketCategoryId));
        keyList.add(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_LOCK_OWNER_CATEGORY, programId, ticketCategoryId));
        keyList.add(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_DARKPOOL_BITMAP, programId, ticketCategoryId));
        redisCache.del(keyList);
    }
}
