package com.ticketflow.program.waitingroom;

import com.ticketflow.constant.DistributedLockConstants;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.core.SpringUtil;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.redisson.lock.LockType;
import com.ticketflow.redisson.util.ServiceLockTool;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 虚拟排队室 AIMD 准入控流器：每秒按节目在途积压调整 grantPerSec 并推进放行水位线。
 * <p>
 * 多实例下通过分布式锁保证同一时刻只有一个实例推进水位，grantPerSec 存 Redis 共享，
 * 避免每个实例各自按本地 grant 对同一 cursor 累加导致放行速度翻倍。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WaitingRoomPaceScheduler {

    private static final long GRANT_TTL_HOURS = 1L;
    private static final long GRANT_ADD_STEP = 200L;

    private final RedisCache redisCache;
    private final ServiceLockTool serviceLockTool;
    /** Redis 读写失败时的本地兜底，不作为多实例共享状态 */
    private final Map<Long, Long> localGrantFallback = new ConcurrentHashMap<>();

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

    /**
     * 每秒一次的调速轮次：抢到分布式锁的实例才推进水位，按在途积压执行 AIMD 调整。
     * <p>
     * 抢锁失败直接返回，避免多实例重复累加同一 cursor 把放行速度放大数倍。
     */
    @Scheduled(fixedDelay = 1000L)
    public void pace() {
        RLock lock = serviceLockTool.getLock(LockType.Reentrant,
                DistributedLockConstants.WAITING_ROOM_PACE_LOCK, new String[]{"global"});
        boolean locked = false;
        try {
            locked = lock.tryLock();
            if (!locked) {
                return;
            }
            doPace();
        } catch (Exception e) {
            log.warn("虚拟排队室调速轮次异常", e);
        } finally {
            if (locked) {
                try {
                    lock.unlock();
                } catch (Exception e) {
                    log.warn("释放排队室调速锁失败", e);
                }
            }
        }
    }

    private void doPace() {
        List<String> seqKeys = redisCache.scan(seqKeyPattern(), 1000);
        if (seqKeys == null || seqKeys.isEmpty()) {
            return;
        }
        for (String key : seqKeys) {
            Long programId = parseProgramId(key);
            if (programId == null) {
                continue;
            }
            long inFlight = readInFlight(programId);
            long grant = readGrant(programId);
            // AIMD：在途低于目标时每秒加 200，高于高水位时乘性减半
            if (inFlight < targetInFlight) {
                grant = Math.min(maxGrantPerSec, grant + GRANT_ADD_STEP);
            } else if (inFlight > highWatermarkInFlight) {
                grant = Math.max(minGrantPerSec, grant / 2L);
            }
            writeGrant(programId, grant);
            try {
                RedisKeyBuild cursorKey = RedisKeyBuild.createRedisKey(
                        RedisKeyManage.WAITING_ROOM_CURSOR, programId);
                redisCache.increment(cursorKey, grant);
            } catch (Exception e) {
                log.warn("虚拟排队室推进放行水位失败 programId : {}", programId, e);
            }
        }
    }

    /**
     * 扫描模式必须带环境前缀：Redis 里的真实 key 是 {@code <prefix>-d_mai_wr_<programId>_seq}，
     * 不带前缀的 pattern 匹配不到任何 key，放行水位将永远不推进。
     */
    private String seqKeyPattern() {
        return SpringUtil.getPrefixDistinctionName() + "-"
                + String.format(RedisKeyManage.WAITING_ROOM_SEQ.getKey(), "*");
    }

    private long readInFlight(Long programId) {
        // 在途积压 = 节目已受理订单号水位 - 已落库水位
        long accepted = readLong(RedisKeyBuild.createRedisKey(RedisKeyManage.ORDER_ACCEPTED_SEQ, programId));
        long persisted = readLong(RedisKeyBuild.createRedisKey(RedisKeyManage.ORDER_PERSISTED_SEQ, programId));
        return Math.max(0L, accepted - persisted);
    }

    private long readGrant(Long programId) {
        try {
            String value = redisCache.get(RedisKeyBuild.createRedisKey(
                    RedisKeyManage.WAITING_ROOM_GRANT, programId), String.class);
            if (value != null && !value.isEmpty()) {
                long grant = Long.parseLong(value);
                localGrantFallback.put(programId, grant);
                return grant;
            }
        } catch (Exception e) {
            log.debug("读取排队室放行速率失败，回退本地值 programId : {}", programId, e);
        }
        return localGrantFallback.getOrDefault(programId, initialGrantPerSec);
    }

    private void writeGrant(Long programId, long grant) {
        localGrantFallback.put(programId, grant);
        try {
            redisCache.set(RedisKeyBuild.createRedisKey(RedisKeyManage.WAITING_ROOM_GRANT, programId),
                    String.valueOf(grant), GRANT_TTL_HOURS, TimeUnit.HOURS);
        } catch (Exception e) {
            log.debug("写入排队室放行速率失败 programId : {}", programId, e);
        }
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
        if (key == null) {
            return null;
        }
        // 兼容环境前缀与集群 hash tag：<prefix>-d_mai_wr_{<programId>}_seq
        int start = key.lastIndexOf("d_mai_wr_");
        int end = key.lastIndexOf("_seq");
        if (start < 0 || end <= start) {
            return null;
        }
        String body = key.substring(start + "d_mai_wr_".length(), end);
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
