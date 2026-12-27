package com.ticketflow.program.service.seat;

import com.ticketflow.program.cache.local.LocalCacheSeatTopology;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.program.seat.SeatLayoutTopology;
import com.ticketflow.program.vo.SeatBitmapVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Base64;
import java.util.concurrent.TimeUnit;

/**
 * 座位位图快照服务：首次访问时从静态拓扑初始化 avail_bm / sold_bm / topo，并返回 Base64 位图。
 */
@Service
@RequiredArgsConstructor
public class SeatBitsetService {

    private static final long BITMAP_TTL_HOURS = 1L;

    private final RedisCache redisCache;
    private final LocalCacheSeatTopology localCacheSeatTopology;

    /**
     * 只保证位图已初始化，不读取/编码位图内容；供下单预检与暗池入口使用。
     */
    public void ensureInitialized(Long programId, Long ticketCategoryId) {
        SeatLayoutTopology topology = localCacheSeatTopology.getOrLoad(programId, ticketCategoryId);
        RedisKeyBuild availKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_AVAIL_BITMAP, programId, ticketCategoryId);
        if (redisCache.getBytes(availKey) != null) {
            return;
        }
        RedisKeyBuild soldKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_SOLD_BITMAP, programId, ticketCategoryId);
        RedisKeyBuild topoKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_TOPOLOGY, programId, ticketCategoryId);
        initializeBitmaps(programId, ticketCategoryId, topology, availKey, soldKey, topoKey);
    }

    /**
     * 读取座位位图快照：可售/已售位图（Base64）、座位总数、拓扑描述符与座位图版本号。
     * <p>
     * 可售位图缺失时按拓扑重建并回写 Redis；已售位图缺失时用拓扑初始状态补齐。
     *
     * @param programId        节目 id
     * @param ticketCategoryId 票档 id
     * @return 位图快照
     */
    public SeatBitmapVo getBitmap(Long programId, Long ticketCategoryId) {
        SeatLayoutTopology topology = localCacheSeatTopology.getOrLoad(programId, ticketCategoryId);
        RedisKeyBuild availKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_AVAIL_BITMAP, programId, ticketCategoryId);
        RedisKeyBuild soldKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_SOLD_BITMAP, programId, ticketCategoryId);
        RedisKeyBuild topoKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_TOPOLOGY, programId, ticketCategoryId);

        byte[] avail = redisCache.getBytes(availKey);
        byte[] sold;
        if (avail == null) {
            initializeBitmaps(programId, ticketCategoryId, topology, availKey, soldKey, topoKey);
            avail = topology.getAvailBytes();
            sold = topology.getSoldBytes();
        } else {
            sold = redisCache.getBytes(soldKey);
            if (sold == null) {
                sold = topology.getSoldBytes();
                redisCache.setBytes(soldKey, sold, BITMAP_TTL_HOURS, TimeUnit.HOURS);
            }
        }
        String version = redisCache.get(RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_VERSION, programId, "all"), String.class);

        SeatBitmapVo vo = new SeatBitmapVo();
        vo.setProgramId(programId);
        vo.setTicketCategoryId(ticketCategoryId);
        vo.setTotalSeats(topology.size());
        vo.setVersion(version);
        vo.setTopology(topology.getTopologyDescriptor());
        vo.setAvailBitmap(Base64.getEncoder().encodeToString(avail));
        vo.setSoldBitmap(Base64.getEncoder().encodeToString(sold));
        return vo;
    }

    private void initializeBitmaps(Long programId, Long ticketCategoryId, SeatLayoutTopology topology,
                                   RedisKeyBuild availKey, RedisKeyBuild soldKey, RedisKeyBuild topoKey) {
        byte[] avail = topology.getAvailBytes();
        byte[] sold = topology.getSoldBytes();
        redisCache.setBytes(availKey, avail, BITMAP_TTL_HOURS, TimeUnit.HOURS);
        redisCache.setBytes(soldKey, sold, BITMAP_TTL_HOURS, TimeUnit.HOURS);
        redisCache.set(topoKey, topology.getTopologyDescriptor(), BITMAP_TTL_HOURS, TimeUnit.HOURS);
        java.util.Map<String, String> denseIndex = new java.util.HashMap<>(topology.size() * 2);
        for (int i = 0; i < topology.size(); i++) {
            denseIndex.put(String.valueOf(topology.getSeatId(i)), String.valueOf(i));
        }
        redisCache.putHash(RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_DENSE_INDEX, programId, ticketCategoryId),
                denseIndex, BITMAP_TTL_HOURS, TimeUnit.HOURS);
    }
}
