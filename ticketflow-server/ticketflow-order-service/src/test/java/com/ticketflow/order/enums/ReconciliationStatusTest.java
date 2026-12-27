package com.ticketflow.order.enums;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 对账状态枚举测试：RECONCILIATION_FAIL 可被识别为需人工关注，且不与其它状态混淆。
 */
class ReconciliationStatusTest {
    @Test
    @DisplayName("ReconciliationStatus 的「有问题」需要人工关注，且不与其它状态混淆")
    void reconciliationFailIsDistinctAndActionable() {
        assertTrue(ReconciliationStatus.RECONCILIATION_FAIL.needsAttention(),
                "对账完成有问题必须被标记为需要关注");
        for (ReconciliationStatus status : ReconciliationStatus.values()) {
            if (status != ReconciliationStatus.RECONCILIATION_FAIL) {
                assertTrue(!status.needsAttention(), status + " 不应被标记为需要关注");
            }
        }
        // 四个状态互不相等（防止有人为了"省一个值"把 FINISH 和 FAIL 合并）
        assertEquals(4, ReconciliationStatus.values().length,
                "对账状态必须是 未对账/无问题/已处理/有问题 四态，合并任意两态都会丢语义");
    }

}
