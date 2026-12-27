package com.ticketflow.program.service.program;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.program.entity.ProgramShowTime;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.program.mapper.ProgramShowTimeMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.program.cache.local.LocalCacheProgramShowTime;
import com.ticketflow.redisson.lock.LockType;
import com.ticketflow.program.util.CacheTtlUtil;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.concurrency.SingleFlight;
import org.redisson.api.RLock;
import org.springframework.stereotype.Service;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static com.ticketflow.constant.DistributedLockConstants.GET_PROGRAM_SHOW_TIME_LOCK;

/**
 * 节目演出时间服务。
 * 管理每场节目的日期时间，多级缓存查询（Caffeine → Redis → 库回填），
 * 被 ProgramService 在查询和创建节目时调用
 */
@Service
@RequiredArgsConstructor
public class ShowTimeService {

    private final RedisCache redisCache;
    private final ProgramShowTimeMapper programShowTimeMapper;
    private final ServiceLockTool serviceLockTool;
    private final LocalCacheProgramShowTime localCacheProgramShowTime;
    private final SingleFlight singleFlight = new SingleFlight();


    /**
     * 多级缓存查询演出时间。
     * Caffeine 本地缓存 → Redis，未命中时查 DB 并回填。
     *
     * @param programId 节目 ID
     * @return 演出时间实体
     */
    public ProgramShowTime getShowTime(Long programId) {
        return localCacheProgramShowTime.getCache(RedisKeyBuild.createRedisKey
                        (RedisKeyManage.PROGRAM_SHOW_TIME, programId).getRelKey(),
                key -> selectProgramShowTimeByProgramId(programId));
    }

    /**
     * 轻量级多级缓存查询（仅查询，不触发 DB 加载）。
     * 仅查本地缓存 + Redis，不会回填缺失数据。
     *
     * @param programId 节目 ID
     * @return 演出时间实体，缓存未命中时返回 null
     */
    public ProgramShowTime getShowTimeLocalOnly(Long programId) {
        ProgramShowTime programShowTimeCache = localCacheProgramShowTime.getCache(RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SHOW_TIME, programId).getRelKey());
        if (Objects.nonNull(programShowTimeCache)) {
            return programShowTimeCache;
        }
        return redisCache.get(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SHOW_TIME,
                programId), ProgramShowTime.class);
    }

    /**
     * 按节目 ID 查询演出时间（双检锁防缓存击穿）。
     * Redis 未命中时从 DB 加载，以节目距离演出时长为 TTL 回填缓存。
     *
     * @param programId 节目 ID
     * @return 演出时间实体
     * @throws TicketFlowFrameException 缓存重建等锁超时（{@code CACHE_LOAD_LOCK_TIMEOUT}）
     */
    public ProgramShowTime selectProgramShowTimeByProgramId(Long programId) {
        return singleFlight.execute("PROGRAM_SHOW_TIME:" + programId, () -> {
            ProgramShowTime programShowTime = redisCache.get(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SHOW_TIME,
                    programId), ProgramShowTime.class);
            if (Objects.nonNull(programShowTime)) {
                return programShowTime;
            }
            RLock lock = serviceLockTool.getLock(LockType.Reentrant, GET_PROGRAM_SHOW_TIME_LOCK,
                    new String[]{String.valueOf(programId)});
            if (!serviceLockTool.tryLock(lock, "GET_PROGRAM_SHOW_TIME_LOCK:" + programId)) {
                // 等超时：先再查一次缓存（可能刚好被填好），仍没有就快速失败，不无锁重建
                programShowTime = redisCache.get(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SHOW_TIME,
                        programId), ProgramShowTime.class);
                if (Objects.nonNull(programShowTime)) {
                    return programShowTime;
                }
                throw new TicketFlowFrameException(BaseCode.CACHE_LOAD_LOCK_TIMEOUT);
            }
            try {
                programShowTime = redisCache.get(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SHOW_TIME,
                        programId), ProgramShowTime.class);
                if (Objects.isNull(programShowTime)) {
                    LambdaQueryWrapper<ProgramShowTime> programShowTimeLambdaQueryWrapper =
                            Wrappers.lambdaQuery(ProgramShowTime.class).eq(ProgramShowTime::getProgramId, programId);
                    programShowTime = Optional.ofNullable(programShowTimeMapper.selectOne(programShowTimeLambdaQueryWrapper))
                            .orElseThrow(() -> new TicketFlowFrameException(BaseCode.PROGRAM_SHOW_TIME_NOT_EXIST));
                    redisCache.set(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SHOW_TIME, programId), programShowTime
                            , CacheTtlUtil.calculateExpireSeconds(programShowTime.getShowTime()), TimeUnit.SECONDS);
                }
                return programShowTime;
            } finally {
                if (lock != null && lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            }
        });
    }

}
