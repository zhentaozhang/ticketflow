package com.ticketflow.program.seat;

/**
 * 同一排内物理连续的座位段；遇到排号变化或列号跳列（物理过道）时断开。
 *
 * @param startBit 该段在票档位图中的起始 denseIdx
 * @param length   该段座位数量
 * @param rowCode  排号
 */
public record ContiguousRowSegment(int startBit, int length, int rowCode) {

    public boolean contains(int denseIdx) {
        return denseIdx >= startBit && denseIdx < startBit + length;
    }
}
