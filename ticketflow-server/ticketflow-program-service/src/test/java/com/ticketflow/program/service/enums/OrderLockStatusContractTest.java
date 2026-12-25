package com.ticketflow.program.service.enums;

import com.ticketflow.enums.SellStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link OrderLockStatus} 的落库契约测试。
 * <p>
 * 这个枚举落在 {@code d_order_lock_record.lock_status}，与 {@code d_seat.sell_status}
 * （{@link SellStatus}）描述的是同一批座位的同一笔订单。两张表的编号在 1/2 上含义相反，
 * 且都是 int，编译器拦不住 {@code sellStatus == lockStatus} 这类跨枚举比较。
 * 本测试把"两组取值集合必须互不相交"固化成可执行约束。
 */
class OrderLockStatusContractTest {

    @Test
    @DisplayName("码值从 11 起，不出现 0 与负数")
    void codesStartAboveTen() {
        for (OrderLockStatus status : OrderLockStatus.values()) {
            assertTrue(status.getCode() != null && status.getCode() > 10,
                    status + " 的码值是 " + status.getCode() + "，必须 > 10 才能与 SellStatus 的 1/2/3 错开");
        }
    }

    @Test
    @DisplayName("码值唯一且语义顺序保持 LOCKED < RELEASED < SOLD")
    void codesAreUniqueAndKeepOrder() {
        Set<Integer> seen = new HashSet<>();
        for (OrderLockStatus status : OrderLockStatus.values()) {
            assertTrue(seen.add(status.getCode()), "出现重复码值 " + status.getCode());
        }
        assertTrue(OrderLockStatus.LOCKED.getCode() < OrderLockStatus.RELEASED.getCode(),
                "LOCKED 必须排在 RELEASED 之前（旧值 1<2 的相对顺序不能变）");
        assertTrue(OrderLockStatus.RELEASED.getCode() < OrderLockStatus.SOLD.getCode(),
                "RELEASED 必须排在 SOLD 之前（旧值 2<3 的相对顺序不能变）");
        assertEquals(3, OrderLockStatus.values().length, "锁座记录必须只有 已锁定/已释放/已售出 三态");
    }

    @Test
    @DisplayName("与 SellStatus 的码值集合完全不相交")
    void codesMustNotOverlapWithSellStatus() {
        // 这是本测试存在的核心理由：同一批座位在两张表里的 "1" 和 "2" 含义相反
        // （SellStatus 1=未售卖 2=锁定，OrderLockStatus 原 1=LOCKED 2=RELEASED）。
        // 一旦取值集合相交，sellStatus == lockStatus 这种比较会算出一个看起来合理的值。
        Set<Integer> sellCodes = new HashSet<>();
        for (SellStatus status : SellStatus.values()) {
            sellCodes.add(status.getCode());
        }
        for (OrderLockStatus status : OrderLockStatus.values()) {
            assertTrue(!sellCodes.contains(status.getCode()),
                    "OrderLockStatus." + status + "(" + status.getCode() + ") 与 SellStatus 的码值重叠，"
                            + "跨枚举比较会得到看似合理的错误结果");
        }
    }

    @Test
    @DisplayName("方向查询传 null 不抛异常")
    void lookupsAreNullSafe() {
        assertEquals("", OrderLockStatus.getMsg(null));
        assertNull(OrderLockStatus.getRc(null));
        assertNotNull(OrderLockStatus.getRc(OrderLockStatus.LOCKED.getCode()));
        assertEquals("", OrderLockStatus.getMsg(999));
        assertNull(OrderLockStatus.getRc(999));
    }
}
