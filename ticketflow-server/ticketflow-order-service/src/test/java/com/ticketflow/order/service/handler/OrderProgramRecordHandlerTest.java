package com.ticketflow.order.service.handler;

import com.ticketflow.order.mapper.OrderMapper;
import com.ticketflow.order.mapper.OrderProgramMapper;
import com.ticketflow.order.mapper.OrderTicketUserMapper;
import com.ticketflow.order.mapper.OrderTicketUserRecordMapper;
import com.ticketflow.redis.RedisCache;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

/**
 * 历史脏键（reduce_null_1）不能让整轮对账抛异常。
 */
class OrderProgramRecordHandlerTest {

    private final OrderProgramRecordHandler handler = new OrderProgramRecordHandler(
            mock(RedisCache.class), mock(OrderMapper.class), mock(OrderTicketUserMapper.class),
            mock(OrderTicketUserRecordMapper.class), mock(OrderProgramMapper.class),
            mock(MeterRegistry.class), mock(TransactionTemplate.class));

    @Test
    void 非法流水键跳过并保留合法键() {
        Map<String, String> records = new LinkedHashMap<>();
        records.put("reduce_null_1", "x");
        records.put("reduce_", "x");
        records.put("reduce_abc_1", "x");
        records.put("reduce_100_200", "x");

        Set<String> keyList = new TreeSet<>();
        assertDoesNotThrow(() -> handler.addKeyList(keyList, records));

        assertEquals(Set.of("100_200"), keyList);
    }
}
