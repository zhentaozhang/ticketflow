package com.ticketflow.program.seat;

import com.ticketflow.program.entity.Seat;
import com.ticketflow.enums.SellStatus;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 静态座位拓扑映射：denseIdx ↔ seatId，紧凑原始类型数组 + 物理连续段。
 * <p>
 * Redis 位图按 Big-Endian 位序：bitOffset 0 位于第 0 字节最高位（0x80）。
 */
public final class SeatLayoutTopology {

    private final Long ticketCategoryId;
    private final long[] seatIds;
    private final int[] rowCodes;
    private final int[] colCodes;
    private final byte[] seatTypes;
    private final long[] priceCents;
    private final Map<Long, Integer> seatIdToDenseIdx;
    private final List<ContiguousRowSegment> segments;
    private final byte[] availBytes;
    private final byte[] soldBytes;
    private final String topologyDescriptor;
    private final String seatIdsCsv;

    private SeatLayoutTopology(Long ticketCategoryId,
                               List<Seat> sortedSeats,
                               List<ContiguousRowSegment> segments) {
        this.ticketCategoryId = ticketCategoryId;
        int size = sortedSeats.size();
        this.seatIds = new long[size];
        this.rowCodes = new int[size];
        this.colCodes = new int[size];
        this.seatTypes = new byte[size];
        this.priceCents = new long[size];
        this.seatIdToDenseIdx = new HashMap<>(size * 2);
        this.segments = List.copyOf(segments);
        int byteLength = (size + 7) >>> 3;
        this.availBytes = new byte[byteLength];
        this.soldBytes = new byte[byteLength];

        for (int i = 0; i < size; i++) {
            Seat seat = sortedSeats.get(i);
            seatIds[i] = seat.getId();
            rowCodes[i] = seat.getRowCode() == null ? 0 : seat.getRowCode();
            colCodes[i] = seat.getColCode() == null ? 0 : seat.getColCode();
            seatTypes[i] = seat.getSeatType() == null ? 0 : seat.getSeatType().byteValue();
            priceCents[i] = toCents(seat.getPrice());
            seatIdToDenseIdx.put(seat.getId(), i);
            if (Objects.equals(seat.getSellStatus(), SellStatus.NO_SOLD.getCode())) {
                setBit(availBytes, i);
            } else if (Objects.equals(seat.getSellStatus(), SellStatus.SOLD.getCode())) {
                setBit(soldBytes, i);
            }
        }
        this.topologyDescriptor = size + "|" + this.segments.stream()
                .map(segment -> segment.startBit() + ":" + segment.length())
                .collect(Collectors.joining(","));
        StringBuilder idsCsv = new StringBuilder(size * 7);
        for (int i = 0; i < size; i++) {
            if (i > 0) {
                idsCsv.append(',');
            }
            idsCsv.append(seatIds[i]);
        }
        this.seatIdsCsv = idsCsv.toString();
    }

    public static SeatLayoutTopology fromSeats(Long ticketCategoryId, List<Seat> seats) {
        List<Seat> sorted = seats == null ? new ArrayList<>() : new ArrayList<>(seats);
        sorted.sort(Comparator
                .comparingInt((Seat seat) -> seat.getRowCode() == null ? Integer.MAX_VALUE : seat.getRowCode())
                .thenComparingInt(seat -> seat.getColCode() == null ? Integer.MAX_VALUE : seat.getColCode())
                .thenComparingLong(seat -> seat.getId() == null ? Long.MAX_VALUE : seat.getId()));

        List<ContiguousRowSegment> segments = new ArrayList<>();
        int segmentStart = 0;
        for (int i = 0; i < sorted.size(); i++) {
            if (i > 0 && !contiguous(sorted.get(i - 1), sorted.get(i))) {
                segments.add(new ContiguousRowSegment(segmentStart, i - segmentStart,
                        sorted.get(i - 1).getRowCode() == null ? 0 : sorted.get(i - 1).getRowCode()));
                segmentStart = i;
            }
        }
        if (!sorted.isEmpty()) {
            Seat last = sorted.get(sorted.size() - 1);
            segments.add(new ContiguousRowSegment(segmentStart, sorted.size() - segmentStart,
                    last.getRowCode() == null ? 0 : last.getRowCode()));
        }
        return new SeatLayoutTopology(ticketCategoryId, sorted, segments);
    }

    private static boolean contiguous(Seat previous, Seat current) {
        Integer previousRow = previous.getRowCode();
        Integer currentRow = current.getRowCode();
        if (!Objects.equals(previousRow, currentRow)) {
            return false;
        }
        Integer previousCol = previous.getColCode();
        Integer currentCol = current.getColCode();
        if (previousCol == null || currentCol == null) {
            return false;
        }
        return currentCol - previousCol <= 1;
    }

    private static long toCents(BigDecimal price) {
        if (price == null) {
            return 0L;
        }
        return price.multiply(BigDecimal.valueOf(100))
                .setScale(0, RoundingMode.HALF_UP)
                .longValue();
    }

    /** 设置位图位：Big-Endian 位序（Java BitSet.toByteArray 是 Little-Endian，不能直接混用）。 */
    public static void setBit(byte[] bitmap, int bitOffset) {
        bitmap[bitOffset >>> 3] |= (byte) (1 << (7 - (bitOffset & 7)));
    }

    /** 读取位图位。 */
    public static boolean getBit(byte[] bitmap, int bitOffset) {
        return (bitmap[bitOffset >>> 3] & (1 << (7 - (bitOffset & 7)))) != 0;
    }

    public int size() {
        return seatIds.length;
    }

    public Long getTicketCategoryId() {
        return ticketCategoryId;
    }

    public long getSeatId(int denseIdx) {
        return seatIds[denseIdx];
    }

    public Integer getDenseIdx(Long seatId) {
        return seatIdToDenseIdx.get(seatId);
    }

    public int getRowCode(int denseIdx) {
        return rowCodes[denseIdx];
    }

    public int getColCode(int denseIdx) {
        return colCodes[denseIdx];
    }

    public int getSeatType(int denseIdx) {
        return seatTypes[denseIdx];
    }

    public long getPriceCents(int denseIdx) {
        return priceCents[denseIdx];
    }

    public List<ContiguousRowSegment> getSegments() {
        return segments;
    }

    public byte[] getAvailBytes() {
        return availBytes.clone();
    }

    public byte[] getSoldBytes() {
        return soldBytes.clone();
    }

    public String getTopologyDescriptor() {
        return topologyDescriptor;
    }

    /** 按 denseIdx 顺序以逗号拼接的座位 id，供自动配座 Lua 精简入参。 */
    public String getSeatIdsCsv() {
        return seatIdsCsv;
    }

    /** 拓扑加载时记录的初始售卖状态（未售卖/已售/锁定）。 */
    public Integer getInitialSellStatus(int denseIdx) {
        if (getBit(availBytes, denseIdx)) {
            return SellStatus.NO_SOLD.getCode();
        }
        if (getBit(soldBytes, denseIdx)) {
            return SellStatus.SOLD.getCode();
        }
        return SellStatus.LOCK.getCode();
    }
}
