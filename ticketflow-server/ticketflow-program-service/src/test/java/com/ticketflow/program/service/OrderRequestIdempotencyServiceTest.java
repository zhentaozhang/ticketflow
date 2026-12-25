package com.ticketflow.program.service;

import com.ticketflow.program.service.order.OrderRequestIdempotencyService;

import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 下单幂等语义测试。
 * <p>
 * 盯的是三件必须成立的事：
 * 1. 同一个 requestId 的重复请求拿到**同一个订单号**，不会二次下单；
 * 2. 首个请求失败后必须放开这个 key，否则一次瞬时故障会让该 id 在 24h 内永久不可用；
 * 3. 首个请求还在处理中时，重复请求被拒绝（而不是再建一单）。
 */
@ExtendWith(MockitoExtension.class)
class OrderRequestIdempotencyServiceTest {

    private static final Long USER_ID = 9001L;
    private static final String REQUEST_ID = "3f7a1c2e-0000-4000-8000-000000000001";
    private static final String ORDER_NUMBER = "800000000000000777";

    @Mock
    private RedisCache redisCache;

    @InjectMocks
    private OrderRequestIdempotencyService service;

    @Test
    void 首次请求正常下单并把订单号写回幂等键() {
        when(redisCache.setIfAbsent(any(RedisKeyBuild.class), eq("PENDING"), anyLong(), eq(TimeUnit.HOURS)))
                .thenReturn(Boolean.TRUE);

        String result = service.execute(USER_ID, REQUEST_ID, () -> ORDER_NUMBER);

        assertEquals(ORDER_NUMBER, result);
        verify(redisCache).set(key(), ORDER_NUMBER, 24L, TimeUnit.HOURS);
    }

    @Test
    void 重复请求直接返回原订单号且不再执行下单动作() {
        when(redisCache.setIfAbsent(any(RedisKeyBuild.class), eq("PENDING"), anyLong(), eq(TimeUnit.HOURS)))
                .thenReturn(Boolean.FALSE);
        when(redisCache.get(any(RedisKeyBuild.class), eq(String.class))).thenReturn(ORDER_NUMBER);

        String result = service.execute(USER_ID, REQUEST_ID, () -> {
            throw new AssertionError("重复请求不能再执行下单动作");
        });

        assertEquals(ORDER_NUMBER, result, "必须返回同一个订单号，而不是建第二张订单");
    }

    @Test
    void 下单失败时释放幂等键以便同一requestId重试() {
        when(redisCache.setIfAbsent(any(RedisKeyBuild.class), eq("PENDING"), anyLong(), eq(TimeUnit.HOURS)))
                .thenReturn(Boolean.TRUE);

        assertThrows(TicketFlowFrameException.class, () -> service.execute(USER_ID, REQUEST_ID, () -> {
            throw new TicketFlowFrameException(BaseCode.CACHE_NOT_READY);
        }));

        verify(redisCache).del(key());
        verify(redisCache, never()).set(any(RedisKeyBuild.class), anyString(), anyLong(), any(TimeUnit.class));
    }

    @Test
    void 首个请求仍在处理中时拒绝并发重复请求() {
        when(redisCache.setIfAbsent(any(RedisKeyBuild.class), eq("PENDING"), anyLong(), eq(TimeUnit.HOURS)))
                .thenReturn(Boolean.FALSE);
        // 一直读到 PENDING：模拟首个请求还没写回订单号
        when(redisCache.get(any(RedisKeyBuild.class), eq(String.class))).thenReturn("PENDING");

        TicketFlowFrameException ex = assertThrows(TicketFlowFrameException.class,
                () -> service.execute(USER_ID, REQUEST_ID, () -> ORDER_NUMBER));

        assertEquals(BaseCode.OPERATION_IS_TOO_FREQUENT_PLEASE_TRY_AGAIN_LATER.getCode(), ex.getCode());
    }

    @Test
    void 未传requestId时退化为无幂等_老客户端行为不变() {
        String result = service.execute(USER_ID, null, () -> ORDER_NUMBER);

        assertEquals(ORDER_NUMBER, result);
        verify(redisCache, never()).setIfAbsent(any(RedisKeyBuild.class), any(), anyLong(), any(TimeUnit.class));
    }

    private RedisKeyBuild key() {
        return RedisKeyBuild.createRedisKey(
                RedisKeyManage.ORDER_REQUEST_IDEMPOTENT, USER_ID, REQUEST_ID);
    }
}
