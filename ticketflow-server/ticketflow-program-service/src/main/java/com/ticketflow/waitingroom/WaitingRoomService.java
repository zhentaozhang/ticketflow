package com.ticketflow.waitingroom;

import com.alibaba.fastjson.JSON;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.security.AdmissionPassSigner;
import com.ticketflow.vo.WaitingRoomVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;

/**
 * 虚拟排队室：取号、轮询、即时放行与通行证签发。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WaitingRoomService {

    private static final String ACTION_ENTER = "enter";
    private static final String ACTION_POLL = "poll";
    private static final String ACTION_CONSUME = "consume";
    private static final RedisScript<String> WAITING_ROOM_SCRIPT = createScript();

    private final RedisCache redisCache;
    private final AdmissionPassSigner admissionPassSigner;

    @Value("${ticketflow.waiting-room.enabled:false}")
    private boolean waitingRoomEnabled = false;

    @Value("${ticketflow.waiting-room.direct-pass-max-in-flight:500}")
    private long directPassMaxInFlight = 500L;

    @Value("${ticketflow.waiting-room.pass-ttl-ms:60000}")
    private long passTtlMillis = 60_000L;

    public boolean isEnabled() {
        return waitingRoomEnabled;
    }

    public WaitingRoomVo enter(Long programId, String userId) {
        if (!waitingRoomEnabled) {
            WaitingRoomVo vo = new WaitingRoomVo();
            vo.setProgramId(programId);
            vo.setSeq(0L);
            vo.setCursor(0L);
            vo.setAdmitted(Boolean.TRUE);
            vo.setAheadCount(0L);
            vo.setEstimatedSeconds(0L);
            vo.setAdmissionPass(admissionPassSigner.issue(userId, programId, 0L));
            return vo;
        }
        if (getInFlight() < directPassMaxInFlight && getQueueBacklog(programId) <= 0) {
            WaitingRoomVo vo = baseVo(programId, 0L, 0L, Boolean.TRUE);
            vo.setAdmissionPass(admissionPassSigner.issue(userId, programId, 0L));
            return vo;
        }
        return execute(programId, userId, ACTION_ENTER, null);
    }

    public WaitingRoomVo poll(Long programId, String userId) {
        WaitingRoomVo vo = execute(programId, userId, ACTION_POLL, null);
        if (Boolean.TRUE.equals(vo.getAdmitted()) && Objects.isNull(vo.getAdmissionPass())) {
            vo.setAdmissionPass(admissionPassSigner.issue(userId, programId, vo.getSeq()));
        }
        return vo;
    }

    public boolean consumePass(Long programId, String userId, String token) {
        var claims = admissionPassSigner.verify(token, userId, programId);
        if (claims.isEmpty()) {
            return false;
        }
        WaitingRoomVo vo = execute(programId, userId, ACTION_CONSUME, claims.get().seqNo());
        return Objects.equals(vo.getSeq(), claims.get().seqNo());
    }

    private WaitingRoomVo execute(Long programId, String userId, String action, Long seqNo) {
        List<String> keys = List.of(
                RedisKeyBuild.createRedisKey(RedisKeyManage.WAITING_ROOM_SEQ, programId).getRelKey(),
                RedisKeyBuild.createRedisKey(RedisKeyManage.WAITING_ROOM_USER_SEQ, programId).getRelKey(),
                RedisKeyBuild.createRedisKey(RedisKeyManage.WAITING_ROOM_CURSOR, programId).getRelKey(),
                RedisKeyBuild.createRedisKey(RedisKeyManage.WAITING_ROOM_USED_BM, programId).getRelKey());
        String result = redisCache.executeScript(WAITING_ROOM_SCRIPT, keys,
                action, userId, seqNo == null ? "0" : String.valueOf(seqNo));
        return parseResult(programId, result, action);
    }

    private WaitingRoomVo parseResult(Long programId, String result, String action) {
        WaitingRoomVo vo = new WaitingRoomVo();
        vo.setProgramId(programId);
        if (result == null) {
            return vo;
        }
        var json = JSON.parseObject(result);
        long seq = json.getLongValue("seq");
        long cursor = json.getLongValue("cursor");
        boolean admitted = json.getBooleanValue("admitted");
        vo.setSeq(seq);
        vo.setCursor(cursor);
        vo.setAdmitted(admitted);
        vo.setAheadCount(Math.max(0, seq - cursor));
        vo.setEstimatedSeconds(Math.max(0, seq - cursor));
        if (ACTION_CONSUME.equals(action) && !admitted) {
            vo.setSeq(0L);
        }
        return vo;
    }

    private WaitingRoomVo baseVo(Long programId, Long seq, Long cursor, Boolean admitted) {
        WaitingRoomVo vo = new WaitingRoomVo();
        vo.setProgramId(programId);
        vo.setSeq(seq);
        vo.setCursor(cursor);
        vo.setAdmitted(admitted);
        vo.setAheadCount(0L);
        vo.setEstimatedSeconds(0L);
        return vo;
    }

    private long getInFlight() {
        String value = redisCache.get(
                RedisKeyBuild.createRedisKey(RedisKeyManage.WAITING_ROOM_SEQ, "in_flight"), String.class);
        if (value == null) {
            return 0L;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private long getQueueBacklog(Long programId) {
        String seqStr = redisCache.get(
                RedisKeyBuild.createRedisKey(RedisKeyManage.WAITING_ROOM_SEQ, programId), String.class);
        String cursorStr = redisCache.get(
                RedisKeyBuild.createRedisKey(RedisKeyManage.WAITING_ROOM_CURSOR, programId), String.class);
        long seq = parseLong(seqStr);
        long cursor = parseLong(cursorStr);
        return Math.max(0, seq - cursor);
    }

    private long parseLong(String value) {
        if (value == null) {
            return 0L;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private static RedisScript<String> createScript() {
        DefaultRedisScript<String> script = new DefaultRedisScript<>();
        script.setLocation(new org.springframework.core.io.ClassPathResource("lua/waitingRoomJoinAndPoll.lua"));
        script.setResultType(String.class);
        return script;
    }

    public long passTtlMillis() {
        return passTtlMillis;
    }

    public void setPassTtlMillis(long passTtlMillis) {
        this.passTtlMillis = passTtlMillis;
    }
}
