package com.ticketflow.program.service.darkpool;

import com.ticketflow.program.service.seat.SeatBitsetService;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.ticketflow.program.cache.local.LocalCacheSeatTopology;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.contract.domain.WaitlistMatchResult;
import com.ticketflow.contract.dto.DarkPoolReleaseDto;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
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
public class ProgramDarkPoolService {

    /** 撮合窗口最多探测队头 20 条候补，防队头阻塞。 */
    private static final int MATCH_WINDOW = 20;
    private static final RedisScript<String> DARK_POOL_SCRIPT = createScript("lua/programSeatDarkPoolMatch.lua");
    private static final RedisScript<String> DARK_POOL_FLUSH_SCRIPT = createScript("lua/programSeatDarkPoolFlush.lua");
    private static final RedisScript<String> DARK_POOL_DUE_SCRIPT = createScript("lua/programSeatDarkPoolDue.lua");

    private final RedisCache redisCache;
    private final LocalCacheSeatTopology localCacheSeatTopology;
    private final SeatBitsetService seatBitsetService;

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
        for (Long seatId : dto.getSeatIds()) {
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
        return parseMatched(result, topology);
    }

    private List<WaitlistMatchResult> parseMatched(String result, SeatLayoutTopology topology) {
        List<WaitlistMatchResult> matches = new ArrayList<>();
        if (result == null) {
            return matches;
        }
        JSONObject json = JSON.parseObject(result);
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
                    log.info("暗池未命中座位延迟回流 programId : {} categoryId : {} count : {}",
                            programId, categoryId, indices.size());
                }
            } catch (Exception e) {
                log.warn("暗池延迟回流失败 member : {}", member, e);
            }
        }
        return flushed;
    }
}
