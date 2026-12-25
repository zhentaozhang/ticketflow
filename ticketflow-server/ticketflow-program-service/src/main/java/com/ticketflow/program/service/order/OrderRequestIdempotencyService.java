package com.ticketflow.program.service.order;

import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * 下单客户端幂等。
 * <p>
 * 解决的问题：{@code @RepeatExecuteLimit(userId, programId)} 只覆盖一个很短的窗口，
 * 而且当节目「不限购」（perAccountLimitPurchaseCount=0）时，限购计数根本不参与拦截。
 * 于是用户双击、前端超时重试、网关重试都会生成**不同的 orderNumber**——那是两张真实订单，
 * 两张票、两次扣款。
 * <p>
 * 语义（与 Stripe 的 Idempotency-Key 一致）：
 * <ul>
 *   <li>客户端为「一次下单意图」生成一个 requestId（UUID），重试时复用同一个；</li>
 *   <li>首个请求把 {@code requestId -> PENDING} 写进 Redis（SETNX + 24h）；</li>
 *   <li>成功后把值改成真实订单号，重复请求直接拿到**同一个订单号**；</li>
 *   <li>失败则立刻删除该键，允许用户用同一个 requestId 重试（失败不是终态）。</li>
 * </ul>
 * 成本是一次 Redis 写 + 一次读；收益是彻底消灭「重复下单」这类工单。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderRequestIdempotencyService {

    /** 幂等窗口：24 小时。足够覆盖用户所有现实中的重试行为，又不会无限占内存。 */
    private static final long TTL_HOURS = 24L;

    /** 首个请求仍在处理中的占位值。订单号是纯数字，不会与之冲突。 */
    private static final String PENDING = "PENDING";

    /** 并发重复请求的等待上限：等这么久还没等到订单号，就按「处理中」拒绝，让客户端稍后重试。 */
    private static final long WAIT_MILLIS = 800L;

    /** 等待期间的轮询间隔。 */
    private static final long POLL_MILLIS = 40L;

    private final RedisCache redisCache;

    /**
     * 带幂等地执行下单动作。
     *
     * @param userId    下单用户（网关身份，不是请求体里的值）
     * @param requestId 客户端生成的一次性请求标识；为空则退化为无幂等（兼容老客户端）
     * @param action    真正的下单动作，返回订单号
     * @return 订单号：本次新建的，或同一 requestId 之前已经创建的那个
     */
    public String execute(Long userId, String requestId, Supplier<String> action) {
        if (requestId == null || requestId.isBlank() || userId == null) {
            return action.get();
        }
        RedisKeyBuild key = RedisKeyBuild.createRedisKey(
                RedisKeyManage.ORDER_REQUEST_IDEMPOTENT, userId, requestId.trim());
        Boolean acquired = redisCache.setIfAbsent(key, PENDING, TTL_HOURS, TimeUnit.HOURS);
        if (!Boolean.TRUE.equals(acquired)) {
            return awaitExistingOrder(key, requestId);
        }
        String orderNumber;
        try {
            orderNumber = action.get();
        } catch (RuntimeException e) {
            // 失败不是终态：放开这个 requestId，让用户能带着同一个 id 重试。
            // 不放开的后果是「一次瞬时失败让这个 id 在 24h 内永久不可用」。
            releaseQuietly(key);
            throw e;
        }
        rememberOrderNumber(key, orderNumber);
        return orderNumber;
    }

    /**
     * 重复请求：等首个请求把订单号写回来。
     * <p>
     * 短暂等待而不是立刻失败，是因为「双击」的两条请求几乎同时到达，
     * 通常几十毫秒内首个请求就会完成；直接报错反而把一个本可以幂等成功的请求变成用户可见的失败。
     */
    private String awaitExistingOrder(RedisKeyBuild key, String requestId) {
        long deadline = System.currentTimeMillis() + WAIT_MILLIS;
        while (System.currentTimeMillis() < deadline) {
            String value = readQuietly(key);
            if (value != null && !PENDING.equals(value)) {
                log.info("下单幂等命中，返回原订单号 requestId : {} orderNumber : {}", requestId, value);
                return value;
            }
            try {
                Thread.sleep(POLL_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        // 首个请求仍在处理中：拒绝这条重复请求，客户端稍后重试即可拿到同一个订单号。
        log.warn("下单幂等键处于处理中，拒绝并发的重复请求 requestId : {}", requestId);
        throw new TicketFlowFrameException(BaseCode.OPERATION_IS_TOO_FREQUENT_PLEASE_TRY_AGAIN_LATER);
    }

    private void rememberOrderNumber(RedisKeyBuild key, String orderNumber) {
        if (orderNumber == null) {
            releaseQuietly(key);
            return;
        }
        try {
            redisCache.set(key, orderNumber, TTL_HOURS, TimeUnit.HOURS);
        } catch (Exception e) {
            // 写不回订单号就必须删键：否则后续重试会读到 PENDING，24h 内都拿不到订单。
            log.error("写入下单幂等键失败，释放该键以避免 PENDING 悬挂 orderNumber : {}", orderNumber, e);
            releaseQuietly(key);
        }
    }

    private String readQuietly(RedisKeyBuild key) {
        try {
            return redisCache.get(key, String.class);
        } catch (Exception e) {
            log.warn("读取下单幂等键失败", e);
            return null;
        }
    }

    private void releaseQuietly(RedisKeyBuild key) {
        try {
            redisCache.del(key);
        } catch (Exception e) {
            log.warn("释放下单幂等键失败", e);
        }
    }
}