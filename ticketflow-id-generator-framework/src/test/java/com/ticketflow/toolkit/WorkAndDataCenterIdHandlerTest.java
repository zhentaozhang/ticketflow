package com.ticketflow.toolkit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WorkAndDataCenterIdHandlerTest {

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Test
    void getWorkAndDataCenterId_parsesRedisResult() {
        when(stringRedisTemplate.execute(any(), anyList(), any(Object[].class)))
                .thenReturn("{\"workId\":5,\"dataCenterId\":3}");
        WorkAndDataCenterIdHandler handler = new WorkAndDataCenterIdHandler(stringRedisTemplate);
        WorkDataCenterId result = handler.getWorkAndDataCenterId();
        assertEquals(5L, result.getWorkId());
        assertEquals(3L, result.getDataCenterId());
    }

    @Test
    void getWorkAndDataCenterId_redisFailure_returnsEmptyWithoutThrowing() {
        when(stringRedisTemplate.execute(any(), anyList(), any(Object[].class)))
                .thenThrow(new RuntimeException("redis down"));
        WorkAndDataCenterIdHandler handler = new WorkAndDataCenterIdHandler(stringRedisTemplate);
        WorkDataCenterId result = handler.getWorkAndDataCenterId();
        assertNotNull(result);
        assertNull(result.getWorkId());
        assertNull(result.getDataCenterId());
    }

    @Test
    void getWorkAndDataCenterId_acquiresLeaseSuccessfully() {
        // slot 37 = 32 * 1 + 5 => dataCenterId = 1, workId = 5
        when(stringRedisTemplate.execute(any(DefaultRedisScript.class),
                eq(Collections.singletonList(WorkAndDataCenterIdHandler.LEASE_KEY)),
                any(), any(), any(), any()))
                .thenReturn(37L);

        WorkAndDataCenterIdHandler handler = new WorkAndDataCenterIdHandler(stringRedisTemplate, "test-instance-1");
        WorkDataCenterId result = handler.getWorkAndDataCenterId();

        assertNotNull(result);
        assertEquals(5L, result.getWorkId());
        assertEquals(1L, result.getDataCenterId());
        assertEquals(37, handler.getAssignedSlot());
        assertEquals("test-instance-1", handler.getInstanceId());

        handler.destroy();
    }

    @Test
    void renewLease_successAndFailure() {
        when(stringRedisTemplate.execute(any(DefaultRedisScript.class),
                eq(Collections.singletonList(WorkAndDataCenterIdHandler.LEASE_KEY)),
                any(), any(), any(), any()))
                .thenReturn(10L);

        WorkAndDataCenterIdHandler handler = new WorkAndDataCenterIdHandler(stringRedisTemplate, "test-instance-2");
        handler.getWorkAndDataCenterId();

        // 续租成功
        when(stringRedisTemplate.execute(any(DefaultRedisScript.class),
                eq(Collections.singletonList(WorkAndDataCenterIdHandler.LEASE_KEY)),
                eq("10"), eq("test-instance-2"), any(), any()))
                .thenReturn(1L);
        assertTrue(handler.renewLease());

        // 续租失败（槽位被收回或锁失效）
        when(stringRedisTemplate.execute(any(DefaultRedisScript.class),
                eq(Collections.singletonList(WorkAndDataCenterIdHandler.LEASE_KEY)),
                eq("10"), eq("test-instance-2"), any(), any()))
                .thenReturn(0L);
        assertFalse(handler.renewLease());

        handler.destroy();
    }

    @Test
    void releaseLease_andDestroy() {
        when(stringRedisTemplate.execute(any(DefaultRedisScript.class),
                eq(Collections.singletonList(WorkAndDataCenterIdHandler.LEASE_KEY)),
                any(), any(), any(), any()))
                .thenReturn(15L);

        WorkAndDataCenterIdHandler handler = new WorkAndDataCenterIdHandler(stringRedisTemplate, "test-instance-3");
        handler.getWorkAndDataCenterId();

        when(stringRedisTemplate.execute(any(DefaultRedisScript.class),
                eq(Collections.singletonList(WorkAndDataCenterIdHandler.LEASE_KEY)),
                eq("15"), eq("test-instance-3")))
                .thenReturn(1L);

        assertTrue(handler.releaseLease());
        assertEquals(-1, handler.getAssignedSlot());

        handler.destroy();
    }
}
