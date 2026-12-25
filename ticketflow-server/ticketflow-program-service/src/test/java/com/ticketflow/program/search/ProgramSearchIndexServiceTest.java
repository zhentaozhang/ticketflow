package com.ticketflow.program.search;

import com.ticketflow.elasticsearch.util.BusinessEsHandle;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.program.service.program.ProgramService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProgramSearchIndexServiceTest {

    private BusinessEsHandle businessEsHandle;
    private RedisCache redisCache;
    private ProgramSearchIndexService service;

    @BeforeEach
    void setUp() {
        businessEsHandle = mock(BusinessEsHandle.class);
        redisCache = mock(RedisCache.class);
        service = new ProgramSearchIndexService(businessEsHandle, mock(ProgramService.class),
                redisCache, new SimpleMeterRegistry());
    }

    @Test
    void deleteDocumentFailureKeepsCompensationMarker() {
        when(businessEsHandle.deleteDocument(anyString(), eq("42"))).thenReturn(false);

        assertFalse(service.deleteProgram(42L));

        verify(redisCache).putHash(any(RedisKeyBuild.class), eq("42"), eq("1"),
                eq(24L), eq(TimeUnit.HOURS));
        verify(redisCache, never()).delForHash(any(RedisKeyBuild.class), anyString());
    }

    @Test
    void deleteDocumentSuccessClearsCompensationMarker() {
        when(businessEsHandle.deleteDocument(anyString(), eq("42"))).thenReturn(true);

        assertTrue(service.deleteProgram(42L));

        verify(redisCache).delForHash(any(RedisKeyBuild.class), eq("42"));
        verify(redisCache, never()).putHash(any(RedisKeyBuild.class), anyString(), anyString(),
                anyLong(), any(TimeUnit.class));
    }
}
