package com.ticketflow.service;

import com.alibaba.fastjson.JSON;
import com.ticketflow.cache.LocalCacheSeatTopology;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.dto.SeatBitsetSyncDto;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.seat.SeatLayoutTopology;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 座位 Bitset 主链路同步服务：把锁座/支付/取消/退款的状态迁移同步到 avail_bm / sold_bm / owner。
 * <p>
 * 与旧三区 Hash 双写过渡：位图首次使用时按静态拓扑初始化，后续每次状态迁移同步更新。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SeatBitsetSyncService {

    private static final RedisScript<Long> SYNC_SCRIPT = createScript();

    private final RedisCache redisCache;
    private final LocalCacheSeatTopology localCacheSeatTopology;
    private final SeatBitsetService seatBitsetService;

    public int syncBySeatIds(Long programId, Long ticketCategoryId, List<Long> seatIds,
                             Integer targetSellStatus, Long orderNumber) {
        if (programId == null || ticketCategoryId == null || seatIds == null || seatIds.isEmpty()) {
            return 0;
        }
        // 首次使用时初始化位图（从 DB 拓扑状态构建）
        seatBitsetService.getBitmap(programId, ticketCategoryId);
        SeatLayoutTopology topology = localCacheSeatTopology.getOrLoad(programId, ticketCategoryId);
        List<Integer> denseIndices = new ArrayList<>();
        for (Long seatId : seatIds) {
            Integer denseIdx = topology.getDenseIdx(seatId);
            if (denseIdx != null) {
                denseIndices.add(denseIdx);
            }
        }
        if (denseIndices.isEmpty()) {
            return 0;
        }
        String action = actionOf(targetSellStatus);
        if (action == null) {
            return 0;
        }
        List<String> keys = List.of(
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_AVAIL_BITMAP,
                        programId, ticketCategoryId).getRelKey(),
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_SOLD_BITMAP,
                        programId, ticketCategoryId).getRelKey(),
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_LOCK_OWNER_CATEGORY,
                        programId, ticketCategoryId).getRelKey(),
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_VERSION,
                        programId, ticketCategoryId).getRelKey());
        Long affected = redisCache.executeScript(SYNC_SCRIPT, keys,
                JSON.toJSONString(denseIndices), action,
                orderNumber == null ? "0" : String.valueOf(orderNumber));
        return affected == null ? 0 : affected.intValue();
    }

    public int sync(SeatBitsetSyncDto dto) {
        if (dto == null) {
            return 0;
        }
        return syncBySeatIds(dto.getProgramId(), dto.getTicketCategoryId(), dto.getSeatIds(),
                dto.getTargetSellStatus(), dto.getOrderNumber());
    }

    private String actionOf(Integer targetSellStatus) {
        if (targetSellStatus == null) {
            return null;
        }
        return switch (targetSellStatus) {
            case 1 -> "release";
            case 2 -> "lock";
            case 3 -> "sell";
            default -> null;
        };
    }

    private static RedisScript<Long> createScript() {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new org.springframework.core.io.ClassPathResource("lua/programSeatBitsetSync.lua"));
        script.setResultType(Long.class);
        return script;
    }
}
