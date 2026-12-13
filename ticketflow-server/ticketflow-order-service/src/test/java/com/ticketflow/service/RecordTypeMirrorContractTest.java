package com.ticketflow.service;

import com.ticketflow.entity.OrderTicketUserRecord;
import com.ticketflow.enums.RecordType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * record_type_code 与 record_type_value 是同一概念的两个表示。
 * <p>
 * code 是权威（落库、参与判断），value 只是 Redis hash field 的可读前缀
 * （需与 Lua 的 KEYS[5] / KEYS[7] 保持同一字符串）。两列同时存在意味着有两个真相源：
 * 手写两处时，加一种类型漏改其中一个就会让 code 与 value 指向不同语义，
 * 而这种错不会编译失败、也不会在正常路径上暴露——只会在对账补偿时按错误顺序重放。
 */
class RecordTypeMirrorContractTest {

    @Test
    @DisplayName("每个码值都能派生出一致的 value 字符串")
    void everyCodeDerivesItsValue() {
        for (RecordType type : RecordType.values()) {
            assertEquals(type.getValue(), RecordType.getValueByCode(type.getCode()),
                    type + " 的 code/value 对应关系不一致");
        }
    }

    @Test
    @DisplayName("未知码与 null 返回 null，不静默兜底成某个类型")
    void unknownCodeReturnsNull() {
        assertNull(RecordType.getValueByCode(null));
        assertNull(RecordType.getValueByCode(999));
    }

    @Test
    @DisplayName("DDL 里不应再有 record_type_value 列")
    void ddlHasNoRecordTypeValueColumn() throws Exception {
        Path root = Path.of(System.getProperty("basedir", ".")).toAbsolutePath();
        while (root != null && !Files.isRegularFile(root.resolve("sql/cloud/ticketflow_order_0.sql"))) {
            root = root.getParent();
        }
        assertTrue(root != null, "找不到仓库根目录（含 sql/cloud）");
        for (String dump : List.of("ticketflow_order_0.sql", "ticketflow_order_1.sql")) {
            String ddl = Files.readString(root.resolve("sql/cloud").resolve(dump), StandardCharsets.UTF_8);
            assertTrue(!ddl.contains("record_type_value"),
                    dump + " 里还有 record_type_value 列：同一概念不应有两处存储");
        }
    }

    @Test
    @DisplayName("任何地方都不许再写 recordTypeValue（该列已删）")
    void noOneMaySetRecordTypeValue() throws Exception {
        List<String> sources = List.of(
                "OrderLifecycleService.java",
                "OrderCreateService.java",
                "OrderTaskService.java");
        Path root = Path.of(System.getProperty("basedir", ".")).toAbsolutePath()
                .resolve("src/main/java/com/ticketflow/service");
        for (String name : sources) {
            String text = Files.readString(root.resolve(name), StandardCharsets.UTF_8);
            assertTrue(!text.contains("setRecordTypeValue"),
                    name + " 里出现了 setRecordTypeValue：record_type_value 列已删除，"
                            + "字符串只在拼 Redis key 的地方由 RecordType.getValueByCode(code) 派生，"
                            + "不要恢复成第二个存储位置");
        }
    }

    @Test
    @DisplayName("实体只保留 code，value 不再落库")
    void entityKeepsOnlyCodeColumn() {
        java.util.Set<String> fieldNames = java.util.Arrays.stream(
                        OrderTicketUserRecord.class.getDeclaredFields())
                .map(java.lang.reflect.Field::getName)
                .collect(java.util.stream.Collectors.toSet());
        assertTrue(fieldNames.contains("recordTypeCode"), "必须保留 recordTypeCode（记录类型的唯一存储）");
        assertTrue(!fieldNames.contains("recordTypeValue"),
                "recordTypeValue 字段应已删除：字符串只在使用点由 RecordType.getValueByCode(code) 派生，"
                        + "不要恢复成第二个存储位置");
    }
}
