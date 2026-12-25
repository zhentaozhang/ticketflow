package com.ticketflow.program.seat;

import com.ticketflow.program.entity.Seat;
import com.ticketflow.enums.SellStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 座位拓扑映射与 Big-Endian 位序测试。
 */
class SeatLayoutTopologyTest {

    private Seat seat(long id, int row, int col, int sellStatus, int type) {
        Seat seat = new Seat();
        seat.setId(id);
        seat.setRowCode(row);
        seat.setColCode(col);
        seat.setSeatType(type);
        seat.setSellStatus(sellStatus);
        seat.setPrice(new BigDecimal("199.00"));
        return seat;
    }

    @Test
    void seatId与denseIdx双向映射无损并保持排序列顺序() {
        List<Seat> seats = List.of(
                seat(102L, 1, 2, SellStatus.NO_SOLD.getCode(), 1),
                seat(101L, 1, 1, SellStatus.NO_SOLD.getCode(), 1),
                seat(201L, 2, 1, SellStatus.NO_SOLD.getCode(), 2));

        SeatLayoutTopology topology = SeatLayoutTopology.fromSeats(6L, seats);

        assertEquals(3, topology.size());
        assertEquals(101L, topology.getSeatId(0));
        assertEquals(102L, topology.getSeatId(1));
        assertEquals(201L, topology.getSeatId(2));
        assertEquals(0, topology.getDenseIdx(101L));
        assertEquals(1, topology.getDenseIdx(102L));
        assertEquals(2, topology.getDenseIdx(201L));
        assertEquals(19900L, topology.getPriceCents(0));
        assertEquals(2, topology.getSeatType(2));
    }

    @Test
    void 同排过道跳列切分为两个连续段_跨过道不连座() {
        List<Seat> seats = new ArrayList<>();
        // 第 1 排 1~10 列，过道后 15~24 列
        for (int col = 1; col <= 10; col++) {
            seats.add(seat(col, 1, col, SellStatus.NO_SOLD.getCode(), 1));
        }
        for (int col = 15; col <= 24; col++) {
            seats.add(seat(100 + col, 1, col, SellStatus.NO_SOLD.getCode(), 1));
        }
        // 第 2 排列 1~2 独立成段
        seats.add(seat(201L, 2, 1, SellStatus.NO_SOLD.getCode(), 1));
        seats.add(seat(202L, 2, 2, SellStatus.NO_SOLD.getCode(), 1));

        SeatLayoutTopology topology = SeatLayoutTopology.fromSeats(6L, seats);

        List<ContiguousRowSegment> segments = topology.getSegments();
        assertEquals(3, segments.size());
        assertEquals(new ContiguousRowSegment(0, 10, 1), segments.get(0));
        assertEquals(new ContiguousRowSegment(10, 10, 1), segments.get(1));
        assertEquals(new ContiguousRowSegment(20, 2, 2), segments.get(2));
        assertFalse(segments.get(0).contains(10));
        assertTrue(segments.get(1).contains(10));
        assertEquals("22|0:10,10:10,20:2", topology.getTopologyDescriptor());
    }

    @Test
    void 三种初始sellStatus构建位图与BigEndian位序精确匹配() {
        List<Seat> seats = new ArrayList<>();
        // denseIdx 0 = 未售(avail=1), 1=锁定(都0), 2=已售(sold=1), 7=未售(bit7), 8=已售(bit8)
        int[] statuses = new int[9];
        for (int i = 0; i < statuses.length; i++) {
            statuses[i] = SellStatus.NO_SOLD.getCode();
        }
        statuses[1] = SellStatus.LOCK.getCode();
        statuses[2] = SellStatus.SOLD.getCode();
        statuses[8] = SellStatus.SOLD.getCode();
        for (int i = 0; i < statuses.length; i++) {
            seats.add(seat(i + 1L, 1, i + 1, statuses[i], 1));
        }

        SeatLayoutTopology topology = SeatLayoutTopology.fromSeats(6L, seats);
        byte[] avail = topology.getAvailBytes();
        byte[] sold = topology.getSoldBytes();

        assertTrue(SeatLayoutTopology.getBit(avail, 0));
        assertFalse(SeatLayoutTopology.getBit(avail, 1));
        assertFalse(SeatLayoutTopology.getBit(avail, 2));
        assertTrue(SeatLayoutTopology.getBit(avail, 7));
        assertFalse(SeatLayoutTopology.getBit(sold, 0));
        assertTrue(SeatLayoutTopology.getBit(sold, 2));
        assertTrue(SeatLayoutTopology.getBit(sold, 8));

        // Redis SETBIT 位序：第 0 位是第 0 字节最高位(0x80)，第 7 位是第 0 字节最低位(0x01)
        assertEquals(0x80, avail[0] & 0x80);
        assertEquals(0x01, avail[0] & 0x01);
        assertEquals(0x00, avail[1] & 0x80);
        assertEquals(0x20, sold[0] & 0xFF);
        assertEquals(0x80, sold[1] & 0x80);

        byte[] explicit = new byte[9];
        for (int offset : new int[]{0, 1, 7, 8}) {
            SeatLayoutTopology.setBit(explicit, offset);
        }
        assertEquals((byte) 0xC1, explicit[0]);
        assertEquals(0x80, explicit[1] & 0xFF);
        assertTrue(SeatLayoutTopology.getBit(explicit, 0));
        assertTrue(SeatLayoutTopology.getBit(explicit, 1));
        assertTrue(SeatLayoutTopology.getBit(explicit, 7));
        assertTrue(SeatLayoutTopology.getBit(explicit, 8));
        assertFalse(SeatLayoutTopology.getBit(explicit, 63));
    }
}
