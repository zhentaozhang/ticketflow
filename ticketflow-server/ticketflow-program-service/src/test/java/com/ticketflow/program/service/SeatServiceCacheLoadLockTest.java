package com.ticketflow.program.service;

import com.ticketflow.program.service.program.ProgramShowTimeService;
import com.ticketflow.program.service.program.TicketCategoryService;
import com.ticketflow.program.service.seat.SeatService;

import com.ticketflow.program.cache.local.LocalCacheSeatTopology;
import com.ticketflow.program.entity.Seat;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.program.seat.SeatLayoutTopology;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.contract.vo.SeatVo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 座位查询测试：元数据来自 DB，售卖状态以位图为权威。
 */
class SeatServiceCacheLoadLockTest {

    private SeatService seatService;
    private RedisCache redisCache;
    private LocalCacheSeatTopology localCacheSeatTopology;

    private static final Long PROGRAM_ID = 10L;
    private static final Long TICKET_CATEGORY_ID = 200L;

    @BeforeEach
    void setUp() {
        redisCache = mock(RedisCache.class);
        localCacheSeatTopology = mock(LocalCacheSeatTopology.class);
        seatService = new SeatService(redisCache, localCacheSeatTopology,
                mock(ProgramShowTimeService.class), mock(TicketCategoryService.class));
    }

    private void stubSeats(Seat... seats) {
        when(localCacheSeatTopology.getOrLoad(PROGRAM_ID, TICKET_CATEGORY_ID))
                .thenReturn(SeatLayoutTopology.fromSeats(TICKET_CATEGORY_ID, List.of(seats)));
    }

    private Seat seat(long id, int row, int col, int status) {
        Seat seat = new Seat();
        seat.setId(id);
        seat.setProgramId(PROGRAM_ID);
        seat.setTicketCategoryId(TICKET_CATEGORY_ID);
        seat.setRowCode(row);
        seat.setColCode(col);
        seat.setSeatType(1);
        seat.setPrice(new BigDecimal("100.00"));
        seat.setSellStatus(status);
        return seat;
    }

    @Test
    void 无位图时回退DB座位状态并按排列排序() {
        stubSeats(seat(2L, 1, 2, SellStatus.NO_SOLD.getCode()),
                seat(1L, 1, 1, SellStatus.LOCK.getCode()));
        when(redisCache.getBytes(any())).thenReturn(null);

        List<SeatVo> result = seatService.listSeat(PROGRAM_ID, TICKET_CATEGORY_ID, 60L, TimeUnit.SECONDS);

        assertEquals(2, result.size());
        assertEquals(1L, result.get(0).getId());
        assertEquals(SellStatus.LOCK.getCode(), result.get(0).getSellStatus());
        assertEquals(SellStatus.NO_SOLD.getCode(), result.get(1).getSellStatus());
    }

    @Test
    void 位图存在时以位图覆盖售卖状态() throws Exception {
        stubSeats(seat(1L, 1, 1, SellStatus.NO_SOLD.getCode()),
                seat(2L, 1, 2, SellStatus.NO_SOLD.getCode()));
        // avail 位 0=1(可售) 1=0(不可售)；sold 位 1=1(已售)
        byte[] avail = new byte[]{(byte) 0x80};
        byte[] sold = new byte[]{(byte) 0x40};
        when(redisCache.getBytes(any())).thenReturn(avail, sold);

        List<SeatVo> result = seatService.listSeat(PROGRAM_ID, TICKET_CATEGORY_ID, 60L, TimeUnit.SECONDS);

        assertEquals(SellStatus.NO_SOLD.getCode(), result.get(0).getSellStatus());
        assertEquals(SellStatus.SOLD.getCode(), result.get(1).getSellStatus());
    }

    @Test
    void 按排读取只返回指定排() {
        stubSeats(seat(1L, 1, 1, SellStatus.NO_SOLD.getCode()),
                seat(2L, 2, 1, SellStatus.NO_SOLD.getCode()));
        when(redisCache.getBytes(any())).thenReturn(null);

        List<SeatVo> result = seatService.listSeatByRows(PROGRAM_ID, TICKET_CATEGORY_ID,
                List.of(1), 60L, TimeUnit.SECONDS);

        assertEquals(1, result.size());
        assertEquals(1L, result.get(0).getId());
    }

    @Test
    void 排级未售索引仅包含可售座位() {
        stubSeats(seat(1L, 1, 1, SellStatus.NO_SOLD.getCode()),
                seat(2L, 1, 2, SellStatus.SOLD.getCode()));
        when(redisCache.getBytes(any())).thenReturn(null);

        Map<String, List<SeatVo>> result = seatService.getRowSeatIndex(PROGRAM_ID, TICKET_CATEGORY_ID);

        assertEquals(1, result.size());
        assertTrue(result.containsKey("1"));
        assertEquals(1, result.get("1").size());
        assertEquals(1L, result.get("1").get(0).getId());
    }
}
