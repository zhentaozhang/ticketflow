package com.ticketflow.program.waitingroom;

import com.ticketflow.redis.RedisCache;
import com.ticketflow.security.AdmissionPassSigner;
import com.ticketflow.program.vo.WaitingRoomVo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.test.util.ReflectionTestUtils;


import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 虚拟排队室服务单测：关闭直通、低负载直通、排队与放行领取通行证。
 */
class WaitingRoomServiceTest {

    private RedisCache redisCache;
    private AdmissionPassSigner signer;
    private WaitingRoomService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redisCache = mock(RedisCache.class);
        signer = new AdmissionPassSigner("v1", "unit-test-secret");
        service = new WaitingRoomService(redisCache, signer);
        ReflectionTestUtils.setField(service, "waitingRoomEnabled", true);
        ReflectionTestUtils.setField(service, "directPassMaxInFlight", 500L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void disabledShouldIssuePassDirectly() {
        ReflectionTestUtils.setField(service, "waitingRoomEnabled", false);

        WaitingRoomVo vo = service.enter(100L, "u1");

        assertTrue(vo.getAdmitted());
        assertNotNull(vo.getAdmissionPass());
        assertTrue(signer.verify(vo.getAdmissionPass(), "u1", 100L).isPresent());
        assertEquals(0L, vo.getSeq());
    }

    @Test
    @SuppressWarnings("unchecked")
    void lowLoadShouldIssuePassWithoutQueueScript() {
        when(redisCache.executeScript(any(RedisScript.class), anyList())).thenReturn("0:0:0");

        WaitingRoomVo vo = service.enter(100L, "u1");

        assertTrue(vo.getAdmitted());
        assertNotNull(vo.getAdmissionPass());
        assertTrue(signer.verify(vo.getAdmissionPass(), "u1", 100L).isPresent());
    }

    @Test
    @SuppressWarnings("unchecked")
    void highLoadShouldQueueAndPollIssuePassWhenAdmitted() {
        when(redisCache.executeScript(any(RedisScript.class), anyList())).thenReturn("1000:0:0");
        when(redisCache.executeScript(any(RedisScript.class), anyList(), any(), any(), any()))
                .thenReturn("{\"code\":0,\"seq\":5,\"cursor\":2,\"admitted\":false}",
                        "{\"code\":0,\"seq\":5,\"cursor\":5,\"admitted\":true}");

        WaitingRoomVo queued = service.enter(100L, "u1");
        assertEquals(5L, queued.getSeq());
        assertEquals(2L, queued.getCursor());
        assertEquals(3L, queued.getAheadCount());
        assertNull(queued.getAdmissionPass());
        assertTrue(!queued.getAdmitted());

        WaitingRoomVo admitted = service.poll(100L, "u1");
        assertTrue(admitted.getAdmitted());
        assertNotNull(admitted.getAdmissionPass());
        var claims = signer.verify(admitted.getAdmissionPass(), "u1", 100L);
        assertTrue(claims.isPresent());
        assertEquals(5L, claims.get().seqNo());
    }

    @Test
    @SuppressWarnings("unchecked")
    void consumeShouldRejectInvalidToken() {
        assertEquals(false, service.consumePass(100L, "u1", "bad-token"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void straightThroughPassShouldBeConsumedWithoutLua() {
        when(redisCache.executeScript(any(RedisScript.class), anyList())).thenReturn("0:0:0");
        WaitingRoomVo vo = service.enter(100L, "u1");
        assertTrue(vo.getAdmitted());
        assertNotNull(vo.getAdmissionPass());
        assertEquals(0L, vo.getSeq());

        assertTrue(service.consumePass(100L, "u1", vo.getAdmissionPass()));
    }

    @Test
    @SuppressWarnings("unchecked")
    void enterShouldIssuePassWhenAlreadyAdmitted() {
        when(redisCache.executeScript(any(RedisScript.class), anyList())).thenReturn("1000:0:0");
        when(redisCache.executeScript(any(RedisScript.class), anyList(), any(), any(), any()))
                .thenReturn("{\"code\":0,\"seq\":5,\"cursor\":5,\"admitted\":true}");

        WaitingRoomVo vo = service.enter(100L, "u1");

        assertTrue(vo.getAdmitted());
        assertNotNull(vo.getAdmissionPass());
        var claims = signer.verify(vo.getAdmissionPass(), "u1", 100L);
        assertTrue(claims.isPresent());
        assertEquals(5L, claims.get().seqNo());
    }
}
