package com.ticketflow.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 支付回调的锁边界：远程调用不得持有订单锁。
 * <p>
 * payCheck 早就改成"锁外查渠道"，但 alipayNotify 的 CANCEL 分支一直漏着——
 * 它在订单锁里直接调 refundClosedOrder，而后者会一路调到 pay-service 和渠道。
 * 渠道一慢，这笔订单的支付回调、取消、其它实例的状态推进全部排队等这把锁。
 * </p>
 */
class AlipayNotifyLockScopeTest {

    @Test
    @DisplayName("alipayNotify 的 CANCEL 分支必须先释放锁再退款")
    void cancelBranchReleasesLockBeforeRefund() throws Exception {
        String source = read("OrderPaymentService.java");

        // 必须从 alipayNotify 方法体内部开始找：文件里有 4 处 CANCEL.getCode()，
        // indexOf 会命中 payCheck 里的那处，导致断言在错误的位置上比对。
        int methodStart = source.indexOf("public String alipayNotify(");
        assertTrue(methodStart > 0, "没找到 alipayNotify，测试需要同步更新");
        int cancelBranch = source.indexOf("OrderStatus.CANCEL.getCode()", methodStart);
        assertTrue(cancelBranch > methodStart, "alipayNotify 里没找到 CANCEL 分支");

        int refundCall = source.indexOf("refundClosedOrder(", cancelBranch);
        assertTrue(refundCall > 0, "CANCEL 分支里没找到 refundClosedOrder 调用");

        // 在退款调用之前必须出现过解锁语句
        String beforeRefund = source.substring(cancelBranch, refundCall);
        assertTrue(beforeRefund.contains("lock.unlock()"),
                "CANCEL 分支必须先解锁再调 refundClosedOrder："
                        + "后者会走到渠道，持锁调远程会把整条订单链路的锁排队拖长");
    }

    private String read(String fileName) throws Exception {
        Path file = Path.of(System.getProperty("basedir", ".")).toAbsolutePath()
                .resolve("src/main/java/com/ticketflow/service").resolve(fileName);
        assertTrue(Files.isRegularFile(file), "找不到源码: " + file);
        return Files.readString(file, StandardCharsets.UTF_8);
    }
}
