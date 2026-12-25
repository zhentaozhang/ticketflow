package com.ticketflow.program.schedule;

import com.ticketflow.observability.Metrics;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.program.search.ProgramSearchIndexService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiPredicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProgramSearchIndexRetryTaskTest {

    private ProgramSearchIndexService indexService;
    private RedisCache redisCache;
    private SimpleMeterRegistry meterRegistry;
    private ProgramSearchIndexRetryTask task;

    @BeforeEach
    void setUp() {
        indexService = mock(ProgramSearchIndexService.class);
        redisCache = mock(RedisCache.class);
        meterRegistry = new SimpleMeterRegistry();
        task = new ProgramSearchIndexRetryTask(indexService, redisCache,
                mock(ServiceLockTool.class), meterRegistry);
    }

    @Test
    void emptyRetrySetRecordsEmptyWithoutTouchingIndex() {
        givenPending(Map.of());

        task.retryPendingIndexes();

        verify(indexService, never()).indexProgram(any());
        assertEquals(1.0, meterRegistry.counter(Metrics.ES_INDEX_RETRY_TOTAL,
                Metrics.RESULT, Metrics.RESULT_EMPTY).count());
    }

    @Test
    void successAndInvalidEntryAreAccountedSeparately() {
        Map<String, String> pending = new LinkedHashMap<>();
        pending.put("10", "1");
        pending.put("not-a-number", "1");
        givenPending(pending);
        when(indexService.indexProgram(10L)).thenReturn(true);

        task.retryPendingIndexes();

        verify(indexService).indexProgram(10L);
        verify(redisCache).delForHash(any(RedisKeyBuild.class), anyString());
        assertEquals(1.0, meterRegistry.counter(Metrics.ES_INDEX_RETRY_TOTAL,
                Metrics.RESULT, Metrics.RESULT_ERROR).count());
    }

    @Test
    void failedIndexIsKeptForNextRound() {
        givenPending(Map.of("10", "1"));
        when(indexService.indexProgram(10L)).thenReturn(false);

        task.retryPendingIndexes();

        verify(indexService).indexProgram(10L);
        verify(redisCache, never()).delForHash(any(RedisKeyBuild.class), anyString());
        assertEquals(1.0, meterRegistry.counter(Metrics.ES_INDEX_RETRY_TOTAL,
                Metrics.RESULT, Metrics.RESULT_ERROR).count());
    }

    @SuppressWarnings("unchecked")
    private void givenPending(Map<String, String> pending) {
        doAnswer(invocation -> {
            BiPredicate<String, String> consumer = invocation.getArgument(2);
            for (Map.Entry<String, String> entry : pending.entrySet()) {
                if (!consumer.test(entry.getKey(), entry.getValue())) {
                    break;
                }
            }
            return null;
        }).when(redisCache).scanHash(any(RedisKeyBuild.class), anyLong(), any());
    }
}
