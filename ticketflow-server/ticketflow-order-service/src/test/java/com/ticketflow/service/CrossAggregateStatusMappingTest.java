package com.ticketflow.service;

import com.ticketflow.enums.OrderStatus;
import com.ticketflow.enums.PayBillStatus;
import com.ticketflow.enums.RecordType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 跨聚合状态枚举的映射契约。
 * <p>
 * {@code OrderStatus}（交易视角）与 {@code PayBillStatus}（资金视角）取值语义一一对应，
 * 但它们是两个独立的状态机。过去 {@code OrderPaymentService.payCheck} 直接比较两个枚举的
 * 数值（{@code Objects.equals(order.getOrderStatus(), payBillStatus)}），靠的是取值恰好对齐。
 * 那种耦合不报错、也不为 null，只是在任一方新增或重排状态后静默算错。
 */
class CrossAggregateStatusMappingTest {

    @Test
    @DisplayName("每个账单状态都能映射到订单状态")
    void everyBillStatusMapsToOrderStatus() {
        for (PayBillStatus billStatus : PayBillStatus.values()) {
            OrderStatus mapped = billStatus.toOrderStatus();
            assertNotNull(mapped, billStatus + " 缺少到 OrderStatus 的映射——"
                    + "新增账单状态时必须显式决定它对应订单的哪个状态，不能留给数值巧合");
        }
    }

    @Test
    @DisplayName("映射是一一对应的，没有两个账单状态映射到同一个订单状态")
    void mappingIsInjective() {
        Set<OrderStatus> seen = new HashSet<>();
        for (PayBillStatus billStatus : PayBillStatus.values()) {
            assertTrue(seen.add(billStatus.toOrderStatus()),
                    billStatus + " 与另一个账单状态映射到了同一个订单状态");
        }
    }

    @Test
    @DisplayName("映射覆盖全部订单状态（没有订单状态是账单无法表达的）")
    void mappingCoversAllOrderStatuses() {
        Set<OrderStatus> mapped = new HashSet<>();
        for (PayBillStatus billStatus : PayBillStatus.values()) {
            mapped.add(billStatus.toOrderStatus());
        }
        for (OrderStatus orderStatus : OrderStatus.values()) {
            assertTrue(mapped.contains(orderStatus),
                    "OrderStatus." + orderStatus + " 没有任何账单状态对应它——"
                            + "说明两个状态机已经分叉，需要显式处理而不是继续比数值");
        }
    }

    @Test
    @DisplayName("补偿重放顺序是显式声明，与码值无关")
    void replayOrderIsExplicitNotCodeOrder() {
        // 业务顺序：先扣减、再改状态、最后增加。任何码值重排都不该影响它。
        assertTrue(RecordType.REDUCE.getReplayOrder() < RecordType.CHANGE_STATUS.getReplayOrder(),
                "扣减必须在改状态之前重放");
        assertTrue(RecordType.CHANGE_STATUS.getReplayOrder() < RecordType.INCREASE.getReplayOrder(),
                "改状态必须在增加之前重放");
        // 用 value 查顺序（对账时手上只有 value 字符串）
        assertEquals(RecordType.REDUCE.getReplayOrder(),
                RecordType.replayOrderOf(RecordType.REDUCE.getValue()));
        // 未知 value 排最后，不当成任何已知类型
        assertEquals(Integer.MAX_VALUE, RecordType.replayOrderOf("unknown-type"));
        assertEquals(Integer.MAX_VALUE, RecordType.replayOrderOf(null));
    }
}
