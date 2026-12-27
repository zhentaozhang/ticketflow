package com.ticketflow.program.seat;

/**
 * 同一排内物理连续的座位段；遇到排号变化或列号跳列（物理过道）时断开。
 *
 * @param startBit 该段在票档位图中的起始 denseIdx
 * @param length   该段座位数量
 * @param rowCode  排号
 */
public record ContiguousRowSegment(int startBit, int length, int rowCode) {

    /**
     * 判断指定 denseIdx 是否落在本连续段内。
     *
     * @param denseIdx 座位在票档位图中的密集下标
     * @return true 表示属于本段
     */
    public boolean contains(int denseIdx) {
        return denseIdx >= startBit && denseIdx < startBit + length;
    }
}
