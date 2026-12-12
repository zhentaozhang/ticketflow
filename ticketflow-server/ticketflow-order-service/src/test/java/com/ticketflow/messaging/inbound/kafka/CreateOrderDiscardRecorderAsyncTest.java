package com.ticketflow.messaging.inbound.kafka;

import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.domain.DiscardOrder;
import com.ticketflow.domain.OrderCreateMq;
import com.ticketflow.enums.DiscardOrderReason;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 丢弃留痕的两条路径：Redis 成功时 DLQ 异步、Redis 失败时 DLQ 必须同步确认。
 * <p>
 * 为什么要分开测：这两种情况对「留痕是否可靠」的要求完全不同。
 * <ul>
 *   <li>Redis 已留痕 → DLQ 只是副本，同步等待 3 秒纯属浪费（批量丢弃时会拖死消费线程）；</li>
 *   <li>Redis 写失败 → DLQ 是唯一出口，必须同步确认；两者都失败就要拒绝提交 offset。</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
class CreateOrderDiscardRecorderAsyncTest {

    private static final Long PROGRAM_ID = 10L;
    private static final Long ORDER_NUMBER = 1001L;

    @Mock
    private RedisCache redisCache;

    @Mock
    private KafkaTemplate<String, String> kafkaTemplate;

    private CreateOrderDiscardRecorder recorder;

    @BeforeEach
    void setUp() {
        recorder = new CreateOrderDiscardRecorder(redisCache, new SimpleMeterRegistry(), kafkaTemplate);
    }

    @Test
    @DisplayName("Redis 留痕成功：DLQ 异步发送，不阻塞消费线程")
    void redisSuccessSendsDlqAsynchronously() {
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenReturn(new CompletableFuture<SendResult<String, String>>());

        assertTrue(recorder.record(orderCreateMq(), DiscardOrderReason.CREATE_ORDER_FAIL, "boom"));

        // 只验证"发出去了"，不等 get()：异步路径一旦有人改成同步等待，这个用例不会因此变慢，
        // 但 record() 的返回值语义会变（失败不再影响 durable），由下一个用例兜住。
        verify(kafkaTemplate).send(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("Redis 留痕失败 + DLQ 成功：仍算留痕成功（保底出口生效）")
    void redisFailureFallsBackToBlockingDlq() {
        doThrow(new IllegalStateException("redis down"))
                .when(redisCache).rightPushForList(any(RedisKeyBuild.class), any(DiscardOrder.class));
        CompletableFuture<SendResult<String, String>> ok = new CompletableFuture<>();
        ok.complete(null);
        when(kafkaTemplate.send(anyString(), anyString(), anyString())).thenReturn(ok);

        assertTrue(recorder.record(orderCreateMq(), DiscardOrderReason.CREATE_ORDER_FAIL, "boom"),
                "Redis 失败但 DLQ 成功时，消息仍有留痕，不能判为失败");
    }

    @Test
    @DisplayName("Redis 与 DLQ 均失败：判为未留痕，调用方必须拒绝提交 offset")
    void bothFailuresReportNotDurable() {
        doThrow(new IllegalStateException("redis down"))
                .when(redisCache).rightPushForList(any(RedisKeyBuild.class), any(DiscardOrder.class));
        CompletableFuture<SendResult<String, String>> failed = new CompletableFuture<>();
        failed.completeExceptionally(new IllegalStateException("kafka down"));
        when(kafkaTemplate.send(anyString(), anyString(), anyString())).thenReturn(failed);

        assertFalse(recorder.record(orderCreateMq(), DiscardOrderReason.CREATE_ORDER_FAIL, "boom"),
                "两条路都失败时必须如实返回 false，否则消息会静默丢失");
    }

    @Test
    @DisplayName("Redis 留痕成功时，DLQ 异步失败不影响返回值")
    void asyncDlqFailureDoesNotAffectDurability() {
        CompletableFuture<SendResult<String, String>> failed = new CompletableFuture<>();
        failed.completeExceptionally(new IllegalStateException("kafka down"));
        when(kafkaTemplate.send(anyString(), anyString(), anyString())).thenReturn(failed);

        assertTrue(recorder.record(orderCreateMq(), DiscardOrderReason.CREATE_ORDER_FAIL, "boom"),
                "Redis 已留痕，DLQ 副本失败不该把结论翻成失败");
    }

    @Test
    @DisplayName("Redis 留痕成功时不再同步等待 DLQ（提交阶段不阻塞）")
    void doesNotBlockOnDlqWhenRedisSucceeded() {
        // 返回一个永不完成的 future：如果实现里还有 get(3s)，这个用例会超时失败
        CompletableFuture<SendResult<String, String>> never = new CompletableFuture<>();
        when(kafkaTemplate.send(anyString(), anyString(), anyString())).thenReturn(never);

        long start = System.nanoTime();
        assertTrue(recorder.record(orderCreateMq(), DiscardOrderReason.CREATE_ORDER_FAIL, "boom"));
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        assertTrue(elapsedMillis < 500L,
                "Redis 已留痕时不应同步等待 DLQ，实际耗时 " + elapsedMillis + "ms");
    }

    private OrderCreateMq orderCreateMq() {
        OrderCreateMq mq = new OrderCreateMq();
        mq.setProgramId(PROGRAM_ID);
        mq.setOrderNumber(ORDER_NUMBER);
        mq.setUserId(1L);
        return mq;
    }
}
