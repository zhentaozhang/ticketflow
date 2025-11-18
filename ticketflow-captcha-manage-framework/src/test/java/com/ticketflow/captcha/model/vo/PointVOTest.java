package com.ticketflow.captcha.model.vo;

import com.alibaba.fastjson.JSON;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * PointVO 测试：它同时是接口出参（序列化给前端）和入参（前端回传后反序列化做校验），
 * 所以既验"序列化字段名"也验"反序列化后值不丢"。
 */
class PointVOTest {

    @Test
    void 序列化字段名与前端约定一致() {
        String json = JSON.toJSONString(new PointVO(120, 45, "key-1"));

        assertTrue(json.contains("\"x\":120"), json);
        assertTrue(json.contains("\"y\":45"), json);
        assertTrue(json.contains("\"secretKey\":\"key-1\""), json);
    }

    @Test
    void 反序列化后坐标与密钥不丢() {
        PointVO point = JSON.parseObject("{\"x\":120,\"y\":45,\"secretKey\":\"key-1\"}", PointVO.class);

        assertEquals(120, point.getX());
        assertEquals(45, point.getY());
        assertEquals("key-1", point.getSecretKey());
    }

    @Test
    void 两参构造器不带密钥() {
        PointVO point = new PointVO(10, 20);

        assertEquals(10, point.getX());
        assertEquals(20, point.getY());
        assertNull(point.getSecretKey());
    }

    @Test
    void equals与hashCode按三字段比较() {
        PointVO a = new PointVO(10, 20, "k");
        PointVO b = new PointVO(10, 20, "k");
        PointVO c = new PointVO(11, 20, "k");

        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
        assertNotEquals(a, c);
        assertNotEquals(a, new PointVO(10, 20, "other"));
        // x/y 是 int 不是 Integer，不能出现 NPE
        assertNotEquals(a, null);
        assertNotEquals(a, "10,20,k");
    }
}
