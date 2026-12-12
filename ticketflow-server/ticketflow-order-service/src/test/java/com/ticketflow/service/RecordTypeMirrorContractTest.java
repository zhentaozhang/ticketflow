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
    @DisplayName("写入点必须从 code 派生 value，不得手写 getValue()")
    void writeSitesDeriveValueFromCode() throws Exception {
        List<String> sources = List.of(
                "OrderLifecycleService.java",
                "OrderCreateService.java");
        Path root = Path.of(System.getProperty("basedir", ".")).toAbsolutePath()
                .resolve("src/main/java/com/ticketflow/service");
        // 精确匹配"手写常量 value"：setRecordTypeValue(RecordType.XXX.getValue())。
        // 不能用 contains("setRecordTypeValue(RecordType.")——那会把合法的
        // setRecordTypeValue(RecordType.getValueByCode(code)) 也判成违规（静态方法调用形如
        // RecordType.getValueByCode，与 RecordType.REDUCE 同前缀）。
        java.util.regex.Pattern handwritten = java.util.regex.Pattern.compile(
                "setRecordTypeValue\\(RecordType\\.[A-Z_]+\\.getValue\\(\\)\\)");
        for (String name : sources) {
            String text = Files.readString(root.resolve(name), StandardCharsets.UTF_8);
            assertTrue(!handwritten.matcher(text).find(),
                    name + " 应改为 setRecordTypeValue(RecordType.getValueByCode(code))："
                            + "两列必须同源，否则加新类型时容易只改一处");
        }
    }

    @Test
    @DisplayName("实体两列类型与可空性正确")
    void entityDeclaresBothColumns() {
        for (var field : OrderTicketUserRecord.class.getDeclaredFields()) {
            String name = field.getName();
            if ("recordTypeCode".equals(name)) {
                assertEquals(Integer.class, field.getType(), "recordTypeCode 必须是 Integer（列可能为 NULL）");
            }
            if ("recordTypeValue".equals(name)) {
                assertEquals(String.class, field.getType(), "recordTypeValue 必须是 String");
            }
        }
    }
}
