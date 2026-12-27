package com.ticketflow.program.waitingroom;

import com.alibaba.fastjson.JSON;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.security.AdmissionPassSigner;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import com.ticketflow.program.vo.WaitingRoomVo;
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

    /** 直通通行证（低负载/关闭排队室时签发）的序号约定 */
    private static final long STRAIGHT_THROUGH_SEQ = 0L;
    private static final String ACTION_ENTER = "enter";
    private static final String ACTION_POLL = "poll";
    private static final String ACTION_CONSUME = "consume";
    private static final RedisScript<String> WAITING_ROOM_SCRIPT =
            createScript("lua/waitingRoomJoinAndPoll.lua");
    private static final RedisScript<String> ENTER_GATE_SCRIPT =
            createScript("lua/waitingRoomEnterGate.lua");

    private final RedisCache redisCache;
    private final AdmissionPassSigner admissionPassSigner;

    @Autowired(required = false)
    private MeterRegistry meterRegistry;

    @Value("${ticketflow.waiting-room.enabled:false}")
    private boolean waitingRoomEnabled = false;

    /** 直通阈值：在途未落库订单低于该值且队列为空才允许直通。 */
    @Value("${ticketflow.waiting-room.direct-pass-max-in-flight:500}")
    private long directPassMaxInFlight = 500L;

    /** 通行证有效期：短时有效，过期需重新取号/轮询，避免长期绕过排队。 */
    @Value("${ticketflow.waiting-room.pass-ttl-ms:60000}")
    private long passTtlMillis = 60_000L;

    /**
     * 排队室是否开启（配置 {@code ticketflow.waiting-room.enabled}，默认 false）。
     */
    public boolean isEnabled() {
        return waitingRoomEnabled;
    }

    /**
     * 排队室取号入口：关闭或低负载时直通放行，否则发号排队。
     * <p>
     * 直通条件：在途未落库订单数低于阈值且当前无人排队；直通与已放行结果都会签发
     * 无状态准入通行证，前端下单时随 {@code X-Admission-Pass} 携带。
     *
     * @param programId 节目 id
     * @param userId    用户 id
     * @return 排队序号、当前放行水位、是否已放行与通行证
     */
    public WaitingRoomVo enter(Long programId, String userId) {
        if (!waitingRoomEnabled) {
            BusinessMetrics.increment(meterRegistry, Metrics.WAITING_ROOM_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_DIRECT_PASS);
            WaitingRoomVo vo = new WaitingRoomVo();
            vo.setProgramId(programId);
            vo.setSeq(0L);
            vo.setCursor(0L);
            vo.setAdmitted(Boolean.TRUE);
            vo.setAheadCount(0L);
            vo.setEstimatedSeconds(0L);
            vo.setAdmissionPass(admissionPassSigner.issue(userId, programId, STRAIGHT_THROUGH_SEQ));
            return vo;
        }
        if (isDirectPassAllowed(programId)) {
            BusinessMetrics.increment(meterRegistry, Metrics.WAITING_ROOM_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_DIRECT_PASS);
            WaitingRoomVo vo = baseVo(programId, 0L, 0L, Boolean.TRUE);
            vo.setAdmissionPass(admissionPassSigner.issue(userId, programId, STRAIGHT_THROUGH_SEQ));
            return vo;
        }
        BusinessMetrics.increment(meterRegistry, Metrics.WAITING_ROOM_TOTAL,
                Metrics.RESULT, Metrics.RESULT_ENTER);
        WaitingRoomVo vo = execute(programId, userId, ACTION_ENTER, null);
        // 已排到水位线（例如上次 enter 后水位推进）时与 poll 一样补签通行证，否则前端拿到 admitted=true
        // 但没有 pass，下单会被网关 AdmissionPassFilter 拦截
        if (Boolean.TRUE.equals(vo.getAdmitted()) && Objects.isNull(vo.getAdmissionPass())) {
            vo.setAdmissionPass(admissionPassSigner.issue(userId, programId, vo.getSeq()));
        }
        return vo;
    }

    /**
     * 轮询放行结果：读取当前水位线判断是否已放行，已放行则补签通行证。
     *
     * @param programId 节目 id
     * @param userId    用户 id
     * @return 最新排队信息与通行证（已放行时）
     */
    public WaitingRoomVo poll(Long programId, String userId) {
        BusinessMetrics.increment(meterRegistry, Metrics.WAITING_ROOM_TOTAL,
                Metrics.RESULT, Metrics.RESULT_POLL);
        WaitingRoomVo vo = execute(programId, userId, ACTION_POLL, null);
        if (Boolean.TRUE.equals(vo.getAdmitted()) && Objects.isNull(vo.getAdmissionPass())) {
            vo.setAdmissionPass(admissionPassSigner.issue(userId, programId, vo.getSeq()));
        }
        return vo;
    }

    /**
     * 下单时消费准入通行证（一证一单）。
     * <p>
     * 验签失败或序号不匹配返回 false；直通通行证（seqNo=0，低负载/关闭排队室时签发）
     * 没有发号记录，不做一次性消费直接放行；正常通行证由 Lua 校验 {@code used_bm} 防止重放。
     *
     * @param programId 节目 id
     * @param userId    用户 id
     * @param token     通行证字符串
     * @return true 表示通行证有效且本次消费成功（或直通无需消费）
     */
    public boolean consumePass(Long programId, String userId, String token) {
        var claims = admissionPassSigner.verify(token, userId, programId);
        if (claims.isEmpty()) {
            BusinessMetrics.increment(meterRegistry, Metrics.WAITING_ROOM_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_CONSUME_REJECTED);
            return false;
        }
        // 直通通行证（seqNo=0，低负载/关闭排队室时签发）没有发号记录，不做一次性消费；
        // 正常通行证（seqNo>0）仍由 Lua 校验 used_bm，防止重放
        if (claims.get().seqNo() <= STRAIGHT_THROUGH_SEQ) {
            return true;
        }
        WaitingRoomVo vo = execute(programId, userId, ACTION_CONSUME, claims.get().seqNo());
        boolean consumed = Objects.equals(vo.getSeq(), claims.get().seqNo());
        if (!consumed) {
            BusinessMetrics.increment(meterRegistry, Metrics.WAITING_ROOM_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_CONSUME_REJECTED);
        }
        return consumed;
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
        // 未放行时把序号清零，让 consumePass 的序号比对失败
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

    private boolean isDirectPassAllowed(Long programId) {
        // 在途量按节目维度统计（accepted - persisted），与 WaitingRoomPaceScheduler 的 AIMD 口径一致
        List<String> keys = List.of(
                RedisKeyBuild.createRedisKey(RedisKeyManage.ORDER_ACCEPTED_SEQ, programId).getRelKey(),
                RedisKeyBuild.createRedisKey(RedisKeyManage.ORDER_PERSISTED_SEQ, programId).getRelKey(),
                RedisKeyBuild.createRedisKey(RedisKeyManage.WAITING_ROOM_SEQ, programId).getRelKey(),
                RedisKeyBuild.createRedisKey(RedisKeyManage.WAITING_ROOM_CURSOR, programId).getRelKey());
        String gate = redisCache.executeScript(ENTER_GATE_SCRIPT, keys);
        // 读取失败时放行，排队室故障不阻断下单
        if (gate == null) {
            return true;
        }
        String[] parts = gate.split(":");
        if (parts.length != 3) {
            return true;
        }
        long inFlight = parseLong(parts[0]);
        long seq = parseLong(parts[1]);
        long cursor = parseLong(parts[2]);
        // 在途低于阈值且无人排队才直通，避免队列有人时插队
        return inFlight < directPassMaxInFlight && Math.max(0, seq - cursor) <= 0;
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

    private static RedisScript<String> createScript(String path) {
        DefaultRedisScript<String> script = new DefaultRedisScript<>();
        script.setLocation(new org.springframework.core.io.ClassPathResource(path));
        script.setResultType(String.class);
        return script;
    }

    /**
     * 通行证有效期（毫秒），默认 60 秒；过期需重新取号/轮询。
     */
    public long passTtlMillis() {
        return passTtlMillis;
    }

    /**
     * 覆盖通行证有效期（测试与配置覆盖用）。
     *
     * @param passTtlMillis 有效期毫秒数
     */
    public void setPassTtlMillis(long passTtlMillis) {
        this.passTtlMillis = passTtlMillis;
    }
}
