package com.ticketflow.program.cache.local;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.ticketflow.program.entity.Seat;
import com.ticketflow.program.mapper.SeatMapper;
import com.ticketflow.program.seat.SeatLayoutTopology;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 座位静态拓扑的进程内缓存（Caffeine）。
 */
@Component
@RequiredArgsConstructor
public class LocalCacheSeatTopology {

    /** 拓扑缓存容量上限，防止长尾节目无限堆积。 */
    private static final long MAX_SIZE = 1000L;

    private final SeatMapper seatMapper;
    private final Cache<String, SeatLayoutTopology> cache = Caffeine.newBuilder()
            .maximumSize(MAX_SIZE)
            .build();

    public SeatLayoutTopology getOrLoad(Long programId, Long ticketCategoryId) {
        return cache.get(key(programId, ticketCategoryId), ignored -> {
            List<Seat> seats = seatMapper.selectList(Wrappers.lambdaQuery(Seat.class)
                    .eq(Seat::getProgramId, programId)
                    .eq(Seat::getTicketCategoryId, ticketCategoryId));
            return SeatLayoutTopology.fromSeats(ticketCategoryId, seats);
        });
    }

    public void evict(Long programId, Long ticketCategoryId) {
        cache.invalidate(key(programId, ticketCategoryId));
    }

    private String key(Long programId, Long ticketCategoryId) {
        return programId + ":" + ticketCategoryId;
    }
}
