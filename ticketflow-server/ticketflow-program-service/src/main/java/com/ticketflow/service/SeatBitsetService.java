package com.ticketflow.service;

import com.ticketflow.cache.LocalCacheSeatTopology;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.seat.SeatLayoutTopology;
import com.ticketflow.vo.SeatBitmapVo;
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

    public SeatBitmapVo getBitmap(Long programId, Long ticketCategoryId) {
        SeatLayoutTopology topology = localCacheSeatTopology.getOrLoad(programId, ticketCategoryId);
        RedisKeyBuild availKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_AVAIL_BITMAP, programId, ticketCategoryId);
        RedisKeyBuild soldKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_SOLD_BITMAP, programId, ticketCategoryId);
        RedisKeyBuild topoKey = RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_TOPOLOGY, programId, ticketCategoryId);

        byte[] avail = redisCache.getBytes(availKey);
        if (avail == null) {
            avail = topology.getAvailBytes();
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
        byte[] sold = redisCache.getBytes(soldKey);
        if (sold == null) {
            sold = topology.getSoldBytes();
            redisCache.setBytes(soldKey, sold, BITMAP_TTL_HOURS, TimeUnit.HOURS);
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
}
