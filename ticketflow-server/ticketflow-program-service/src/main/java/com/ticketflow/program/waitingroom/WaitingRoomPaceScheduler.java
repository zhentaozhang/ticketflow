package com.ticketflow.program.waitingroom;

import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 虚拟排队室 AIMD 准入控流器：每秒按在途积压调整 grantPerSec 并推进放行水位线。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WaitingRoomPaceScheduler {

    private final RedisCache redisCache;
    private final Map<Long, Long> grantPerSecByProgram = new ConcurrentHashMap<>();

    @Value("${ticketflow.waiting-room.target-in-flight:1500}")
    private long targetInFlight = 1500L;

    @Value("${ticketflow.waiting-room.high-watermark-in-flight:4000}")
    private long highWatermarkInFlight = 4000L;

    @Value("${ticketflow.waiting-room.min-grant-per-sec:20}")
    private long minGrantPerSec = 20L;

    @Value("${ticketflow.waiting-room.max-grant-per-sec:2000}")
    private long maxGrantPerSec = 2000L;

    @Value("${ticketflow.waiting-room.initial-grant-per-sec:200}")
    private long initialGrantPerSec = 200L;

    @Scheduled(fixedDelay = 1000L)
    public void pace() {
        // 单轮最多扫描 1000 个节目，限制调度耗时
        List<String> seqKeys = redisCache.scan("d_mai_wr_*_seq", 1000);
        if (seqKeys == null || seqKeys.isEmpty()) {
            return;
        }
        long inFlight = readInFlight();
        for (String key : seqKeys) {
            Long programId = parseProgramId(key);
            if (programId == null) {
                continue;
            }
            long grant = grantPerSecByProgram.getOrDefault(programId, initialGrantPerSec);
            // AIMD：在途低于目标时每秒加 200，高于高水位时乘性减半
            if (inFlight < targetInFlight) {
                grant = Math.min(maxGrantPerSec, grant + 200L);
            } else if (inFlight > highWatermarkInFlight) {
                grant = Math.max(minGrantPerSec, grant / 2L);
            }
            grantPerSecByProgram.put(programId, grant);
            try {
                RedisKeyBuild cursorKey = RedisKeyBuild.createRedisKey(
                        RedisKeyManage.WAITING_ROOM_CURSOR, programId);
                redisCache.increment(cursorKey, grant);
            } catch (Exception e) {
                log.warn("虚拟排队室推进放行水位失败 programId : {}", programId, e);
            }
        }
    }

    private long readInFlight() {
        // 在途积压 = 已受理订单号水位 - 已落库水位
        long accepted = readLong(RedisKeyBuild.createRedisKey(RedisKeyManage.ORDER_ACCEPTED_SEQ));
        long persisted = readLong(RedisKeyBuild.createRedisKey(RedisKeyManage.ORDER_PERSISTED_SEQ));
        return Math.max(0L, accepted - persisted);
    }

    private long readLong(RedisKeyBuild key) {
        String value = redisCache.get(key, String.class);
        if (value == null) {
            return 0L;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private Long parseProgramId(String key) {
        String prefix = "d_mai_wr_";
        String suffix = "_seq";
        if (key == null || !key.startsWith(prefix) || !key.endsWith(suffix)) {
            return null;
        }
        String body = key.substring(prefix.length(), key.length() - suffix.length());
        // 兼容集群 hash tag：Redis key 中的 programId 可能被 {...} 包裹
        if (body.startsWith("{") && body.endsWith("}")) {
            body = body.substring(1, body.length() - 1);
        }
        try {
            return Long.parseLong(body);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
