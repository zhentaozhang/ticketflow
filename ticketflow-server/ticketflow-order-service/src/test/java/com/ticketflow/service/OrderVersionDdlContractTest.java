package com.ticketflow.service;

import com.ticketflow.enums.ProgramOrderVersion;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {d_order.order_version} 的 DDL 默认值必须等于「当前唯一可用的版本」。
 * <p>
 * 这条约束不是形式主义：节目服务的 operateProgramData 对非 V2 直接抛
 * ORDER_LOCK_STATE_CONFLICT（V1 的策略实现早已不存在）。如果 DDL 默认值还是 1，
 * 任何一条漏赋值 orderVersion 的插入路径都会写出一个「看起来合法的 V1 订单」，
 * 而这笔订单之后的每一次支付/取消/退款座位操作都会失败——且失败原因指向「锁座状态冲突」，
 * 与真正的原因（版本默认值错了）毫无关系。
 */
class OrderVersionDdlContractTest {

    /** 建表脚本文件名；仓库根目录由 {@link #repoRoot()} 向上查找，避免依赖模块层级。 */
    private static final List<String> DDL_FILES = List.of(
            "ticketflow_order_0.sql",
            "ticketflow_order_1.sql");

    private static final Pattern ORDER_VERSION_COLUMN = Pattern.compile(
            "`order_version`[^,]*?DEFAULT\\s+'?(\\d+)'?");

    @Test
    @DisplayName("DDL 的 order_version 默认值必须是当前唯一可用的版本")
    void ddlDefaultMustMatchOnlyUsableVersion() throws IOException {
        int expected = ProgramOrderVersion.V2_VERSION.getValue();
        List<Integer> defaults = readDefaults();
        assertFalse(defaults.isEmpty(), "没在 DDL 里找到 order_version 列，正则可能已失效");
        for (Integer actual : defaults) {
            assertEquals(expected, actual,
                    "order_version 的 DDL 默认值是 " + actual + "，但当前唯一可用的版本是 " + expected
                            + "（V1 无策略实现，节目服务会直接拒绝非 V2 的座位操作）。"
                            + "默认值落成不可用版本，会让漏赋值的历史路径永久失败。");
        }
    }

    @Test
    @DisplayName("每个 order 库的 dump 都要覆盖到 order_version")
    void everyOrderDumpDeclaresTheColumn() throws IOException {
        for (String file : DDL_FILES) {
            String content = Files.readString(resolve(file), StandardCharsets.UTF_8);
            assertTrue(content.contains("`order_version`"),
                    file + " 里没有 order_version 列，说明建表脚本已漂移");
        }
    }

    private List<Integer> readDefaults() throws IOException {
        List<Integer> result = new ArrayList<>();
        for (String file : DDL_FILES) {
            String content = Files.readString(resolve(file), StandardCharsets.UTF_8);
            Matcher matcher = ORDER_VERSION_COLUMN.matcher(content);
            while (matcher.find()) {
                result.add(Integer.parseInt(matcher.group(1)));
            }
        }
        return result;
    }

    private Path resolve(String fileName) {
        return repoRoot().resolve("sql/cloud").resolve(fileName);
    }

    /**
     * 向上查找含 {@code sql/cloud} 的目录作为仓库根。
     * <p>
     * 不写死 {@code ../..}：模块在 reactor 里的层级会变（现在是 ticketflow-server/ 下的子模块，
     * 以后并回一层就对不上了），写死相对路径的护栏测试一改目录就静默失效。
     */
    private Path repoRoot() {
        Path current = Path.of(System.getProperty("basedir", ".")).toAbsolutePath();
        while (current != null) {
            if (Files.isRegularFile(current.resolve("sql/cloud/ticketflow_order_0.sql"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("从 basedir 向上找不到含 sql/cloud 的仓库根目录");
    }
}
