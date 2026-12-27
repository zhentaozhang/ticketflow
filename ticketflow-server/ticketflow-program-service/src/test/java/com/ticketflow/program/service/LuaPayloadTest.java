package com.ticketflow.program.service;

import com.alibaba.fastjson.JSON;
import com.ticketflow.program.domain.LuaSeat;
import com.ticketflow.contract.domain.LuaSeatUser;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lua 入参序列化测试：大数值 id 以 JSON 字符串输出，避免精度丢失。
 */
class LuaPayloadTest {

    @Test
    void largeIdsAreSerializedAsJsonStrings() {
        LuaSeat seat = new LuaSeat();
        seat.setId("820000000000000001");
        seat.setTicketCategoryId("820000000000000002");
        seat.setTicketUserId("820000000000000003");
        seat.setPrice(new BigDecimal("100.00"));

        String seatJson = JSON.toJSONString(seat);
        String seatUserJson = JSON.toJSONString(
                new LuaSeatUser("820000000000000001", "820000000000000003"));

        assertTrue(seatJson.contains("\"id\":\"820000000000000001\""));
        assertTrue(seatJson.contains("\"ticketCategoryId\":\"820000000000000002\""));
        assertTrue(seatJson.contains("\"ticketUserId\":\"820000000000000003\""));
        assertTrue(seatUserJson.contains("\"seatId\":\"820000000000000001\""));
        assertTrue(seatUserJson.contains("\"ticketUserId\":\"820000000000000003\""));
    }
}
