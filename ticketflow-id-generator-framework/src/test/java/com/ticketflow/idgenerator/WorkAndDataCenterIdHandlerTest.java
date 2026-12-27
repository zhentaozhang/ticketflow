package com.ticketflow.idgenerator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * WorkId/DataCenterId 租约处理器测试：租约获取、续约/失败计数、释放与停机销毁，以及租约不可用时快速失败而非碰撞发号。
 */
@ExtendWith(MockitoExtension.class)
class WorkAndDataCenterIdHandlerTest {

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    /**
     * 租约失败必须启动失败，不能回退到另一套自增命名空间。
     * <p>
     * 那套 {@code snowflake_work_id} / {@code snowflake_data_center_id} 自增计数器
     * 完全不读 snowflake:slots:lease，两个命名空间互不知情：
     * 实例 A 持 slot=5、实例 B 回退拿到 workId=5，同毫秒同 sequence 就是重复 ID。
     * 宁可起不来，也不带着可能碰撞的 workerId 发号。
     */
    @Test
    void getWorkAndDataCenterId_leaseUnavailable_failsFastInsteadOfColliding() {
        when(stringRedisTemplate.execute(any(DefaultRedisScript.class),
                eq(Collections.singletonList(WorkAndDataCenterIdHandler.LEASE_KEY)),
                any(), any(), any(), any()))
                .thenThrow(new RuntimeException("redis down"));
        WorkAndDataCenterIdHandler handler = new WorkAndDataCenterIdHandler(stringRedisTemplate, "test-instance-2");

        assertThrows(IllegalStateException.class, handler::getWorkAndDataCenterId,
                "租约拿不到时必须失败启动，而不是换一套 ID 分配继续发号");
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
