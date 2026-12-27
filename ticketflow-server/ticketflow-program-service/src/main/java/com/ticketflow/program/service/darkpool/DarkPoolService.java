package com.ticketflow.program.service.darkpool;

import com.ticketflow.program.service.seat.SeatBitsetService;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.ticketflow.program.cache.local.LocalCacheSeatTopology;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.contract.domain.WaitlistMatchResult;
import com.ticketflow.contract.dto.DarkPoolReleaseDto;
import com.ticketflow.contract.dto.DarkPoolRollbackDto;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.redis.RedisKeyBuild;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import com.ticketflow.program.seat.SeatLayoutTopology;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 节目侧暗池释放与候补撮合入口。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DarkPoolService {

    /** 撮合窗口最多探测队头 20 条候补，防队头阻塞。 */
    private static final int MATCH_WINDOW = 20;
    private static final RedisScript<String> DARK_POOL_SCRIPT = createScript("lua/programSeatDarkPoolMatch.lua");
    private static final RedisScript<String> DARK_POOL_FLUSH_SCRIPT = createScript("lua/programSeatDarkPoolFlush.lua");
    private static final RedisScript<String> DARK_POOL_DUE_SCRIPT = createScript("lua/programSeatDarkPoolDue.lua");
    private static final RedisScript<String> DARK_POOL_ROLLBACK_SCRIPT = createScript("lua/programSeatDarkPoolRollback.lua");
    private static final RedisScript<Long> DARK_POOL_REQUEUE_SCRIPT = createLongScript("lua/programSeatDarkPoolRequeue.lua");

    private final RedisCache redisCache;
    private final LocalCacheSeatTopology localCacheSeatTopology;
    private final SeatBitsetService seatBitsetService;

    @Autowired(required = false)
    private MeterRegistry meterRegistry;

    /**
     * 释放座位进入暗池并尝试撮合候补（订单取消/退款释放座位时调用）。
     * <p>
     * 将座位 id 转成 denseIdx 后执行撮合 Lua（最多探测队头 {@code MATCH_WINDOW=20} 条候补）：
     * 命中的候补被移出队列、座位归属切到预生成订单号；入参非法或没有有效座位时返回空列表。
     *
     * @param dto 节目、票档与释放的座位 id 列表
     * @return 撮合结果（含候补号、预生成订单号、座位 id 与 denseIdx）
     */
    public List<WaitlistMatchResult> releaseAndMatch(DarkPoolReleaseDto dto) {
        if (dto == null || dto.getProgramId() == null || dto.getTicketCategoryId() == null
                || dto.getSeatIds() == null || dto.getSeatIds().isEmpty()) {
            return List.of();
        }
        Long programId = dto.getProgramId();
        Long ticketCategoryId = dto.getTicketCategoryId();
        seatBitsetService.ensureInitialized(programId, ticketCategoryId);
        SeatLayoutTopology topology = localCacheSeatTopology.getOrLoad(programId, ticketCategoryId);
        List<Integer> denseIndices = new ArrayList<>();
        java.util.Set<Long> seenSeatIds = new java.util.HashSet<>();
        for (Long seatId : dto.getSeatIds()) {
            if (seatId == null || !seenSeatIds.add(seatId)) {
                continue;
            }
            Integer denseIdx = topology.getDenseIdx(seatId);
            if (denseIdx != null) {
                denseIndices.add(denseIdx);
            }
        }
        if (denseIndices.isEmpty()) {
            return List.of();
        }
        List<String> keys = List.of(
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_DARKPOOL_BITMAP,
                        programId, ticketCategoryId).getRelKey(),
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_AVAIL_BITMAP,
                        programId, ticketCategoryId).getRelKey(),
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_LOCK_OWNER_CATEGORY,
                        programId, ticketCategoryId).getRelKey(),
                RedisKeyBuild.createRedisKey(RedisKeyManage.WAITLIST_ZSET,
                        programId, ticketCategoryId).getRelKey(),
                RedisKeyBuild.createRedisKey(RedisKeyManage.DARKPOOL_DELAYED).getRelKey());
        String result = redisCache.executeScript(DARK_POOL_SCRIPT, keys,
                JSON.toJSONString(denseIndices), topology.getTopologyDescriptor(),
                String.valueOf(MATCH_WINDOW), String.valueOf(programId), String.valueOf(ticketCategoryId));
        List<WaitlistMatchResult> matches = parseMatched(result, topology);
        for (int i = 0; i < matches.size(); i++) {
            BusinessMetrics.increment(meterRegistry, Metrics.DARKPOOL_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_MATCHED);
        }
        return matches;
    }

    private List<WaitlistMatchResult> parseMatched(String result, SeatLayoutTopology topology) {
        List<WaitlistMatchResult> matches = new ArrayList<>();
        if (result == null || result.isBlank()) {
            return matches;
        }
        JSONObject json;
        try {
            json = JSON.parseObject(result);
        } catch (Exception e) {
            log.warn("暗池撮合脚本返回无法解析 result : {}", result, e);
            return matches;
        }
        if (json == null) {
            return matches;
        }
        JSONArray array = json.getJSONArray("matched");
        if (array == null) {
            return matches;
        }
        for (int i = 0; i < array.size(); i++) {
            JSONObject item = array.getJSONObject(i);
            String member = item.getString("member");
            // member 格式：waitlistNo:userId:count:requireContiguous:preGeneratedOrderNumber
            String[] parts = member == null ? new String[0] : member.split(":");
            WaitlistMatchResult match = new WaitlistMatchResult();
            if (parts.length >= 5) {
                match.setWaitlistNo(Long.parseLong(parts[0]));
                match.setUserId(Long.parseLong(parts[1]));
                match.setCount(Integer.parseInt(parts[2]));
            }
            if (item.getString("orderNumber") != null) {
                match.setOrderNumber(Long.parseLong(item.getString("orderNumber")));
            }
            JSONArray indexArray = item.getJSONArray("indices");
            List<Integer> denseIndices = new ArrayList<>();
            List<Long> seatIds = new ArrayList<>();
            if (indexArray != null) {
                for (int j = 0; j < indexArray.size(); j++) {
                    int idx = indexArray.getIntValue(j);
                    denseIndices.add(idx);
                    if (idx >= 0 && idx < topology.size()) {
                        seatIds.add(topology.getSeatId(idx));
                    }
                }
            }
            match.setDenseIndices(denseIndices);
            match.setSeatIds(seatIds);
            matches.add(match);
        }
        return matches;
    }

    /**
     * 暗池撮合后建单失败/候补已失效时，回滚预生成订单号对座位归属的占用，恢复为公海可售。
     */
    public int rollbackMatched(DarkPoolRollbackDto dto) {
        if (dto == null || dto.getProgramId() == null || dto.getTicketCategoryId() == null
                || dto.getOrderNumber() == null || dto.getSeatIds() == null || dto.getSeatIds().isEmpty()) {
            return 0;
        }
        Long programId = dto.getProgramId();
        Long ticketCategoryId = dto.getTicketCategoryId();
        seatBitsetService.ensureInitialized(programId, ticketCategoryId);
        SeatLayoutTopology topology = localCacheSeatTopology.getOrLoad(programId, ticketCategoryId);
        List<Integer> denseIndices = new ArrayList<>();
        java.util.Set<Long> seenSeatIds = new java.util.HashSet<>();
        for (Long seatId : dto.getSeatIds()) {
            if (seatId == null || !seenSeatIds.add(seatId)) {
                continue;
            }
            Integer denseIdx = topology.getDenseIdx(seatId);
            if (denseIdx != null) {
                denseIndices.add(denseIdx);
            }
        }
        if (denseIndices.isEmpty()) {
            return 0;
        }
        List<String> keys = List.of(
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_AVAIL_BITMAP,
                        programId, ticketCategoryId).getRelKey(),
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_LOCK_OWNER_CATEGORY,
                        programId, ticketCategoryId).getRelKey());
        String result = redisCache.executeScript(DARK_POOL_ROLLBACK_SCRIPT, keys,
                JSON.toJSONString(denseIndices), String.valueOf(dto.getOrderNumber()));
        int rolledBack = result == null ? 0 : Integer.parseInt(result);
        if (rolledBack > 0) {
            BusinessMetrics.increment(meterRegistry, Metrics.DARKPOOL_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_ROLLBACK);
        }
        return rolledBack;
    }

    /**
     * 将暗池中未匹配的座位刷回公海位图，并清除 owner。
     */
    public List<Integer> flushDarkPool(Long programId, Long ticketCategoryId) {
        List<String> keys = List.of(
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_DARKPOOL_BITMAP,
                        programId, ticketCategoryId).getRelKey(),
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_AVAIL_BITMAP,
                        programId, ticketCategoryId).getRelKey(),
                RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_LOCK_OWNER_CATEGORY,
                        programId, ticketCategoryId).getRelKey());
        String result = redisCache.executeScript(DARK_POOL_FLUSH_SCRIPT, keys);
        List<Integer> indices = new ArrayList<>();
        if (result == null) {
            return indices;
        }
        JSONObject json = JSON.parseObject(result);
        JSONArray array = json.getJSONArray("indices");
        if (array != null) {
            for (int i = 0; i < array.size(); i++) {
                indices.add(array.getIntValue(i));
            }
        }
        return indices;
    }

    /** 回流失败重新入队：延迟队列已由 DUE 脚本原子取走，失败不回队会让暗池座位永久滞留 */
    private void requeueDelayed(String member) {
        try {
            long dueMs = System.currentTimeMillis() + 5000L + (System.currentTimeMillis() % 10000L);
            redisCache.executeScript(DARK_POOL_REQUEUE_SCRIPT,
                    List.of(RedisKeyBuild.createRedisKey(RedisKeyManage.DARKPOOL_DELAYED).getRelKey()),
                    member, String.valueOf(dueMs));
        } catch (Exception e) {
            log.error("暗池回流失败后重新入队失败，需人工处理 member : {}", member, e);
        }
    }

    private static RedisScript<Long> createLongScript(String path) {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new org.springframework.core.io.ClassPathResource(path));
        script.setResultType(Long.class);
        return script;
    }

    private static RedisScript<String> createScript(String path) {
        DefaultRedisScript<String> script = new DefaultRedisScript<>();
        script.setLocation(new org.springframework.core.io.ClassPathResource(path));
        script.setResultType(String.class);
        return script;
    }

    /**
     * 处理到期（5~15s 随机抖动）的暗池回流任务。
     *
     * @return 本次回流的节目票档数
     */
    public int flushDueDarkPools() {
        List<String> keys = List.of(
                RedisKeyBuild.createRedisKey(RedisKeyManage.DARKPOOL_DELAYED).getRelKey());
        // 单轮最多回流 50 个票档，避免一次扫太多
        String result = redisCache.executeScript(DARK_POOL_DUE_SCRIPT, keys,
                String.valueOf(System.currentTimeMillis()), "50");
        if (result == null) {
            return 0;
        }
        JSONArray due = JSON.parseArray(result);
        int flushed = 0;
        for (int i = 0; i < due.size(); i++) {
            String member = due.getString(i);
            if (member == null) {
                continue;
            }
            String[] parts = member.split(":");
            if (parts.length != 2) {
                continue;
            }
            try {
                Long programId = Long.parseLong(parts[0]);
                Long categoryId = Long.parseLong(parts[1]);
                List<Integer> indices = flushDarkPool(programId, categoryId);
                if (!indices.isEmpty()) {
                    flushed++;
                    BusinessMetrics.increment(meterRegistry, Metrics.DARKPOOL_TOTAL,
                            Metrics.RESULT, Metrics.RESULT_FLUSHED);
                    log.info("暗池未命中座位延迟回流 programId : {} categoryId : {} count : {}",
                            programId, categoryId, indices.size());
                }
            } catch (Exception e) {
                log.warn("暗池延迟回流失败，重新写入延迟队列待下轮重试 member : {}", member, e);
                BusinessMetrics.increment(meterRegistry, Metrics.DARKPOOL_TOTAL,
                        Metrics.RESULT, Metrics.RESULT_FLUSH_FAILED);
                requeueDelayed(member);
            }
        }
        return flushed;
    }
}
