package com.ticketflow.enums;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 落库状态枚举的契约测试。
 * <p>
 * 这些枚举的值写进数据库，所以它们的取值一旦 "随意" 就是数据问题，而不是编译问题。
 * 本测试把四条规则固化成可执行约束：
 * <ol>
 *   <li><b>不允许负数</b>：负值在 MySQL 索引范围扫描、跨语言序列化（JS falsy、Go 零值）、
 *       以及 "字段缺失 vs 有值" 的区分上都是坑；</li>
 *   <li><b>不允许 0</b>：0 与 Java int 默认值同形，漏赋值会被静默读成某个具体状态
 *       （{@code RecordType.CHANGE_STATUS} 曾等于 0，正是这个问题）；</li>
 *   <li><b>码值唯一</b>：同一枚举内不允许两个常量共用一个值；</li>
 *   <li><b>方向查询安全</b>：{@code getMsg}/{@code getRc} 传 null 必须返回空/ null，
 *       而不是 NPE —— 这些方法会被 "列可能为 NULL" 的查询路径调用。</li>
 * </ol>
 * 新增落库枚举时，把它加进 {@link #persistedEnums()} 即可获得同样保护。
 */
class PersistedEnumContractTest {

    /**
     * 所有会落库的状态枚举的码值，按枚举名分组。
     * <p>
     * 只放真正落库的枚举：{@code VerifyCaptcha}/{@code ProgramOrderVersion} 这类
     * 只用于内存判断或字符串标识，不受这几条约束。
     */
    private static Map<String, List<Integer>> persistedEnumCodes() {
        Map<String, List<Integer>> map = new LinkedHashMap<>();
        map.put("OrderStatus", codes(OrderStatus.values(), OrderStatus::getCode));
        map.put("PayBillStatus", codes(PayBillStatus.values(), PayBillStatus::getCode));
        map.put("SellStatus", codes(SellStatus.values(), SellStatus::getCode));
        map.put("ReconciliationStatus", codes(ReconciliationStatus.values(), ReconciliationStatus::getCode));
        map.put("RefundStatus", codes(RefundStatus.values(), RefundStatus::getCode));
        map.put("RecordType", codes(RecordType.values(), RecordType::getCode));
        map.put("MessageSendStatus", codes(MessageSendStatus.values(), MessageSendStatus::getCode));
        map.put("MessageConsumerStatus", codes(MessageConsumerStatus.values(), MessageConsumerStatus::getCode));
        return map;
    }

    /** 把枚举常量按给定访问器抽成码值列表。 */
    private static <T> List<Integer> codes(T[] constants, java.util.function.Function<T, Integer> getter) {
        List<Integer> result = new java.util.ArrayList<>(constants.length);
        for (T constant : constants) {
            result.add(getter.apply(constant));
        }
        return result;
    }

    @Test
    @DisplayName("落库枚举不允许 <= 0 的码值")
    void persistedEnumsHaveNoNegativeCodes() {
        persistedEnumCodes().forEach((name, codeList) -> {
            for (Integer code : codeList) {
                assertTrue(code != null && code > 0,
                        name + " 的码值是 " + code
                                + "，落库枚举不允许 <= 0（负值在索引扫描与跨语言零值语义上都是坑，"
                                + "0 与 int 默认值同形会被静默误读）");
            }
        });
    }

    @Test
    @DisplayName("落库枚举码值唯一")
    void persistedEnumsHaveUniqueCodes() {
        persistedEnumCodes().forEach((name, codeList) -> {
            Set<Integer> seen = new HashSet<>();
            for (Integer code : codeList) {
                assertTrue(seen.add(code), name + " 出现重复码值 " + code);
            }
        });
    }

    @Test
    @DisplayName("方向查询传 null 不抛异常")
    void lookupsAreNullSafe() {
        assertEquals("", OrderStatus.getMsg(null));
        assertEquals("", PayBillStatus.getMsg(null));
        assertEquals("", SellStatus.getMsg(null));
        assertEquals("", ReconciliationStatus.getMsg(null));
        assertEquals("", RecordType.getMsg(null));
        assertEquals("", MessageSendStatus.getMsg(null));
        assertEquals("", MessageConsumerStatus.getMsg(null));

        assertNull(PayBillStatus.getRc(null));
        assertNull(ReconciliationStatus.getRc(null));
        assertNull(MessageSendStatus.getRc(null));
        assertNull(MessageConsumerStatus.getRc(null));
    }

    @Test
    @DisplayName("PayBillStatus 必须有退款在途态，且与 OrderStatus 数值刻意错开")
    void payBillStatusMustExpressRefundInFlight() {
        // 账单缺「退款在途」时只能挂在 PAY，「在途」与「已收妥」无法区分：
        // 重复申请拦不住、对账也看不出差异。这条断言防止有人把 REFUNDING 删掉。
        assertNotNull(PayBillStatus.REFUNDING, "PayBillStatus 必须保留 REFUNDING 在途态");

        // 两组取值必须互不相交：数值相同会让人在排查时"看一眼数字就以为等价"，
        // 也会让 == / equals 这种比较在缺映射时"恰好正确"，从而掩盖真正的耦合。
        // 跨枚举等价判断一律走 PayBillStatus#toOrderStatus()。
        java.util.Set<Integer> orderCodes = new java.util.HashSet<>();
        for (OrderStatus status : OrderStatus.values()) {
            orderCodes.add(status.getCode());
        }
        for (PayBillStatus status : PayBillStatus.values()) {
            assertTrue(!orderCodes.contains(status.getCode()),
                    "PayBillStatus." + status + "(" + status.getCode() + ") 与 OrderStatus 的码值重叠，"
                            + "应当走 toOrderStatus() 做显式映射而不是靠数值巧合");
        }

        assertTrue(PayBillStatus.REFUNDING.isLockedForChannelWriteback(),
                "退款在途必须拒绝渠道状态回写，否则会被渠道的 TRADE_SUCCESS 覆盖回 PAY");
        assertTrue(PayBillStatus.PAY.isLockedForChannelWriteback(), "已支付必须拒绝渠道回写");
        assertTrue(PayBillStatus.REFUND.isLockedForChannelWriteback(), "已退单必须拒绝渠道回写");
        assertTrue(PayBillStatus.CANCEL.isLockedForChannelWriteback(), "已取消必须拒绝渠道回写");
        assertTrue(PayBillStatus.REFUND.isTerminal(), "已退单是资金终态");
    }

    @Test
    @DisplayName("RecordType 的排序序关系保持 reduce < changeStatus < increase")
    void recordTypeKeepsOrderingAfterRenumber() {
        // OrderTaskService 用 Comparator.comparingInt(RecordType.getCodeByValue(...)) 排补偿顺序。
        // 码值从 -1/0/1 改成 1/2/3 后，相对大小必须不变，否则补偿会被按错误顺序重放。
        int reduce = RecordType.REDUCE.getCode();
        int changeStatus = RecordType.CHANGE_STATUS.getCode();
        int increase = RecordType.INCREASE.getCode();
        assertTrue(reduce < changeStatus, "reduce 必须排在 changeStatus 之前");
        assertTrue(changeStatus < increase, "changeStatus 必须排在 increase 之前");

        // value 字符串是 Redis 侧的流水键组成，不能随码值一起改
        assertEquals("reduce", RecordType.REDUCE.getValue());
        assertEquals("changeStatus", RecordType.CHANGE_STATUS.getValue());
        assertEquals("increase", RecordType.INCREASE.getValue());
    }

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