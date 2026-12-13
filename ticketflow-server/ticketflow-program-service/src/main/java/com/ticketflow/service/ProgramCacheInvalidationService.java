package com.ticketflow.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.cache.LocalCacheProgram;
import com.ticketflow.cache.LocalCacheProgramGroup;
import com.ticketflow.cache.LocalCacheProgramShowTime;
import com.ticketflow.cache.LocalCacheTicketCategory;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.entity.Program;
import com.ticketflow.entity.Seat;
import com.ticketflow.entity.TicketCategory;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.mapper.ProgramMapper;
import com.ticketflow.mapper.SeatMapper;
import com.ticketflow.mapper.TicketCategoryMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.redis.stream.RedisStreamPushHandler;
import io.micrometer.core.instrument.MeterRegistry;
import com.ticketflow.vo.ProgramVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 节目元数据/库存派生缓存的失效与重置保护。
 * <p>
 * 只有本类负责删 Redis、本地缓存和广播；事务内调用方只登记 afterCommit，避免其他请求在
 * 事务提交前回源旧数据并重新填回。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProgramCacheInvalidationService {

    private final ProgramMapper programMapper;
    private final TicketCategoryMapper ticketCategoryMapper;
    private final SeatMapper seatMapper;
    private final RedisCache redisCache;
    private final RedisStreamPushHandler redisStreamPushHandler;
    private final LocalCacheProgram localCacheProgram;
    private final LocalCacheProgramGroup localCacheProgramGroup;
    private final LocalCacheProgramShowTime localCacheProgramShowTime;
    private final LocalCacheTicketCategory localCacheTicketCategory;
    private final MeterRegistry meterRegistry;

    public void evictProgramMetadataAfterCommit(Long programId) {
        runAfterCommit(() -> evictProgramMetadata(programId));
    }

    public void evictProgramInventoryAfterCommit(Long programId) {
        runAfterCommit(() -> evictProgramInventory(programId));
    }

    /**
     * 库存重置/座位编辑前置保护：仍有锁定或已售座位时禁止整段删除库存缓存。
     * 这些座位可能尚未通过 outbox 写回节目 DB，直接删缓存再重建会把已锁/已售座位复活。
     */
    public void assertNoLiveInventory(Long programId, Long ticketCategoryId) {
        List<RedisKeyBuild> sensitiveKeys = List.of(
                RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH, programId, ticketCategoryId),
                RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_SEAT_SOLD_RESOLUTION_HASH, programId, ticketCategoryId),
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_LOCK_OWNER, programId));
        List<Boolean> exists = redisCache.hasKeys(sensitiveKeys);
        if (exists != null && exists.stream().anyMatch(Boolean.TRUE::equals)) {
            throw new TicketFlowFrameException(BaseCode.OPERATE_ORDER_STATUS_NOT_PERMIT.getCode(),
                    "该节目/票档仍有锁定或已售座位，禁止直接重置库存；请先确认无在途订单");
        }
        Long liveSeats = seatMapper.selectCount(Wrappers.lambdaQuery(Seat.class)
                .eq(Seat::getProgramId, programId)
                .eq(Seat::getTicketCategoryId, ticketCategoryId)
                .ne(Seat::getSellStatus, SellStatus.NO_SOLD.getCode()));
        if (liveSeats != null && liveSeats > 0) {
            throw new TicketFlowFrameException(BaseCode.OPERATE_ORDER_STATUS_NOT_PERMIT.getCode(),
                    "该节目/票档在数据库中仍有锁定或已售座位，禁止直接重置库存");
        }
    }

    private void evictProgramMetadata(Long programId) {
        Program program = programMapper.selectById(programId);
        List<RedisKeyBuild> keys = new ArrayList<>(4);
        keys.add(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM, programId));
        if (program != null && program.getProgramGroupId() != null) {
            keys.add(RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_GROUP, program.getProgramGroupId()));
        }
        keys.add(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SHOW_TIME, programId));
        keys.add(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_TICKET_CATEGORY_LIST, programId));
        redisCache.del(keys);
        Long programGroupId = program != null ? program.getProgramGroupId() : null;
        delLocalCache(programId, programGroupId);
        String payload = programGroupId != null
                ? (programId + ":" + programGroupId) : String.valueOf(programId);
        // 广播失败不能让整个失效流程失败：
        // Redis 的 key 已经删了、本机本地缓存也已失效，这两件事才是"这次刷新是否生效"的关键；
        // push 只影响"其它实例的本地缓存什么时候跟上"，而本地缓存本身有 TTL 上界兜底。
        // 若在这里抛出，调用方（afterCommit 回调）会把一次"大部分已成功"的失效当成整体失败，
        // 运维看到的是"缓存刷新失败"，实际只差一个广播。
        try {
            redisStreamPushHandler.push(payload);
            BusinessMetrics.increment(meterRegistry, Metrics.CACHE_INVALIDATION_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_SUCCESS);
        } catch (Exception e) {
            log.error("缓存失效广播失败（本机缓存已失效，其它实例靠 TTL 兜底）programId : {}", programId, e);
            BusinessMetrics.increment(meterRegistry, Metrics.CACHE_INVALIDATION_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_ERROR);
        }
    }

    private void evictProgramInventory(Long programId) {
        List<RedisKeyBuild> keys = new ArrayList<>(16);
        keys.add(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_LOCK_OWNER, programId));
        List<TicketCategory> ticketCategories = ticketCategoryMapper.selectList(
                Wrappers.lambdaQuery(TicketCategory.class)
                        .eq(TicketCategory::getProgramId, programId)
                        .select(TicketCategory::getId));
        for (TicketCategory ticketCategory : ticketCategories) {
            Long ticketCategoryId = ticketCategory.getId();
            keys.add(RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_SEAT_NO_SOLD_RESOLUTION_HASH, programId, ticketCategoryId));
            keys.add(RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_SEAT_LOCK_RESOLUTION_HASH, programId, ticketCategoryId));
            keys.add(RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_SEAT_SOLD_RESOLUTION_HASH, programId, ticketCategoryId));
            keys.add(RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_SEAT_ROW_INDEX, programId, ticketCategoryId));
            keys.add(RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_TICKET_REMAIN_NUMBER_HASH_RESOLUTION, programId, ticketCategoryId));
            // 排级座位 id 索引与座位图版本号也是派生数据：库存重建后座位集合会变，
            // 旧索引会指向不存在的座位、旧版本号会让客户端的条件请求误判"没变"。
            keys.add(RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_SEAT_ROW_SEAT_IDS, programId, ticketCategoryId));
            keys.add(RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_SEAT_VERSION, programId, ticketCategoryId));
            keys.add(RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_SEAT_EMPTY_PLACEHOLDER, programId, ticketCategoryId));
        }
        keys.add(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_VERSION, programId, "all"));
        // 大 Hash 用 UNLINK 异步释放，避免阻塞 Redis 主线程。
        redisCache.unlink(keys);
        localCacheTicketCategory.del(programId);
    }

    private void runAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    /**
     * 删除指定节目的本地缓存。纯内存操作，不查 MySQL，避免全实例广播时击穿数据库。
     */
    public void delLocalCache(Long programId, Long programGroupId) {
        log.info("删除本地缓存 programId : {}, programGroupId : {}", programId, programGroupId);
        String programRelKey = RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM, programId).getRelKey();
        if (Objects.nonNull(programGroupId)) {
            localCacheProgramGroup.del(
                    RedisKeyBuild.createRedisKey(
                            RedisKeyManage.PROGRAM_GROUP, programGroupId).getRelKey());
        } else {
            ProgramVo cachedProgram = localCacheProgram.getCache(programRelKey);
            if (Objects.nonNull(cachedProgram) && Objects.nonNull(cachedProgram.getProgramGroupId())) {
                localCacheProgramGroup.del(RedisKeyBuild.createRedisKey(
                        RedisKeyManage.PROGRAM_GROUP, cachedProgram.getProgramGroupId()).getRelKey());
            }
        }
        localCacheProgram.del(programRelKey);
        localCacheProgramShowTime.del(
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SHOW_TIME, programId).getRelKey());
        localCacheTicketCategory.del(programId);
    }
}
