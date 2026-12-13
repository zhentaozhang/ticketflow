package com.ticketflow.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link JacksonCustom} 与 {@link DateJsonDeserializer} 的前后端 JSON 契约回归测试。
 */
class JacksonCustomContractTest {

    private static ObjectMapper objectMapper;

    @BeforeAll
    static void setUp() {
        Jackson2ObjectMapperBuilder builder = new Jackson2ObjectMapperBuilder();
        new JacksonCustom().customize(builder);
        objectMapper = builder.build();
    }

    static class SampleDto {
        private Long id;
        private Integer status;
        private Date createdAt;
        private String name;
        private List<String> tags;
        private Integer nullableCount;

        public Long getId() {
            return id;
        }

        public void setId(Long id) {
            this.id = id;
        }

        public Integer getStatus() {
            return status;
        }

        public void setStatus(Integer status) {
            this.status = status;
        }

        public Date getCreatedAt() {
            return createdAt;
        }

        public void setCreatedAt(Date createdAt) {
            this.createdAt = createdAt;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public List<String> getTags() {
            return tags;
        }

        public void setTags(List<String> tags) {
            this.tags = tags;
        }

        public Integer getNullableCount() {
            return nullableCount;
        }

        public void setNullableCount(Integer nullableCount) {
            this.nullableCount = nullableCount;
        }
    }

    static class DateHolder {
        private Date value;

        public Date getValue() {
            return value;
        }

        public void setValue(Date value) {
            this.value = value;
        }
    }

    @Test
    void serialize_enforcesTypeAndNullContracts() throws Exception {
        SampleDto dto = new SampleDto();
        // 超出 JS Number.MAX_SAFE_INTEGER (2^53 - 1) 的 64 位 Long，必须输出为 JSON 字符串
        dto.setId(9007199254740993L);
        dto.setStatus(200);
        LocalDateTime ldt = LocalDateTime.of(2026, 8, 4, 12, 30, 45);
        dto.setCreatedAt(Date.from(ldt.atZone(ZoneId.systemDefault()).toInstant()));
        dto.setName(null);
        dto.setTags(null);
        dto.setNullableCount(null);

        String json = objectMapper.writeValueAsString(dto);
        JsonNode root = objectMapper.readTree(json);

        assertTrue(root.get("id").isTextual(), "Long 必须序列化为字符串以防止 JS 精度丢失");
        assertEquals("9007199254740993", root.get("id").asText());

        assertTrue(root.get("status").isInt(), "Integer 必须保持原生数字类型");
        assertEquals(200, root.get("status").intValue());

        assertTrue(root.get("createdAt").isTextual());
        assertEquals("2026-08-04 12:30:45", root.get("createdAt").asText());

        assertTrue(root.get("name").isTextual(), "String null 应序列化为空串");
        assertEquals("", root.get("name").asText());

        assertTrue(root.get("tags").isArray(), "List null 应序列化为空数组");
        assertEquals(0, root.get("tags").size());

        assertTrue(root.get("nullableCount").isNull(), "Integer null 应保持 JSON null，不得篡改为空串");
    }

    @Test
    void deserialize_supportsAllDateJsonDeserializerFormats() throws Exception {
        DateHolder yearMonth = objectMapper.readValue("{\"value\":\"2026-08\"}", DateHolder.class);
        assertEquals(LocalDateTime.of(2026, 8, 1, 0, 0, 0), toLocalDateTime(yearMonth.getValue()));

        DateHolder dateOnly = objectMapper.readValue("{\"value\":\"2026-08-04\"}", DateHolder.class);
        assertEquals(LocalDateTime.of(2026, 8, 4, 0, 0, 0), toLocalDateTime(dateOnly.getValue()));

        DateHolder dateMinute = objectMapper.readValue("{\"value\":\"2026-08-04 12:30\"}", DateHolder.class);
        assertEquals(LocalDateTime.of(2026, 8, 4, 12, 30, 0), toLocalDateTime(dateMinute.getValue()));

        DateHolder dateSecond = objectMapper.readValue("{\"value\":\"2026-08-04 12:30:45\"}", DateHolder.class);
        assertEquals(LocalDateTime.of(2026, 8, 4, 12, 30, 45), toLocalDateTime(dateSecond.getValue()));

        DateHolder slashDateSecond = objectMapper.readValue("{\"value\":\"2026/08/04 12:30:45\"}", DateHolder.class);
        assertEquals(LocalDateTime.of(2026, 8, 4, 12, 30, 45), toLocalDateTime(slashDateSecond.getValue()));

        long epochMillis = 1700000000000L;
        DateHolder epoch = objectMapper.readValue("{\"value\":\"" + epochMillis + "\"}", DateHolder.class);
        assertNotNull(epoch.getValue());
        assertEquals(epochMillis, epoch.getValue().getTime());

        DateHolder empty = objectMapper.readValue("{\"value\":\"\"}", DateHolder.class);
        assertNull(empty.getValue());
    }

    private static LocalDateTime toLocalDateTime(Date date) {
        assertNotNull(date);
        return date.toInstant().atZone(ZoneId.systemDefault()).toLocalDateTime();
    }
}
