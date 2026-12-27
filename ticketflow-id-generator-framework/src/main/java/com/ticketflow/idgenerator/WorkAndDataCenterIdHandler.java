package com.ticketflow.idgenerator;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scripting.support.ResourceScriptSource;

import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * WorkId/DataCenterId 处理器。
 * <p>
 * 采用 Redis 租约与续约机制分配 Snowflake 的机器 ID (workId: 0~31) 与数据中心 ID (dataCenterId: 0~31)。
 * 共有 1024 个互斥槽位（slot: 0~1023，workId = slot % 32, dataCenterId = slot / 32）。
 * 实例启动时申请槽位租约，后台线程定期心跳续约；实例正常下线时优雅释放槽位；
 * 若实例异常退出，租约在 TTL 到期后自动过期供新实例复用，彻底解决递增溢出碰撞风险。
 */
@Slf4j
public final class WorkAndDataCenterIdHandler implements DisposableBean {

    public static final String LEASE_KEY = "snowflake:slots:lease";
    public static final int TOTAL_SLOTS = 1024;
    public static final long LEASE_TTL_MS = 60_000L;
    public static final long RENEW_INTERVAL_MS = 20_000L;

    /**
     * 连续续约失败达到该阈值后，判定租约已丢失并发出严重告警。
     * 此时本实例仍持有旧 workId/dataCenterId 发号，与抢到同槽位的新实例存在 ID 碰撞风险，
     * 必须人工介入（重启实例重新申请槽位）或由健康检查摘除流量。
     */
    private static final int RENEW_FAILURE_ALERT_THRESHOLD = 3;

    private final StringRedisTemplate stringRedisTemplate;
    private final String instanceId;

    private DefaultRedisScript<Long> assignScript;
    private DefaultRedisScript<Long> renewScript;
    private DefaultRedisScript<Long> releaseScript;

    private volatile int assignedSlot = -1;

    /**
     * 心跳线程。startHeartbeat 与 destroy 都会读写它，两处必须用同一把锁
     * （本对象的监视器），否则停机时可能 shutdown 一个刚被替换掉的新 executor，
     * 留下孤儿线程继续续约。
     */
    private ScheduledExecutorService heartbeatExecutor;

    /**
     * 连续续约失败计数（成功续约后归零）。达到 {@link #RENEW_FAILURE_ALERT_THRESHOLD} 时发严重告警，
     * 并对外暴露 {@link #isLeaseHealthy()} 供健康检查摘除流量。
     */
    private final java.util.concurrent.atomic.AtomicInteger renewFailureCount = new java.util.concurrent.atomic.AtomicInteger();

    public WorkAndDataCenterIdHandler(StringRedisTemplate stringRedisTemplate) {
        this(stringRedisTemplate, UUID.randomUUID().toString());
    }

    public WorkAndDataCenterIdHandler(StringRedisTemplate stringRedisTemplate, String instanceId) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.instanceId = instanceId;
        initScripts();
    }

    private void initScripts() {
        try {
            assignScript = new DefaultRedisScript<>();
            assignScript.setScriptSource(new ResourceScriptSource(
                    new ClassPathResource("lua/snowflakeLeaseAssign.lua")));
            assignScript.setResultType(Long.class);

            renewScript = new DefaultRedisScript<>();
            renewScript.setScriptSource(new ResourceScriptSource(
                    new ClassPathResource("lua/snowflakeLeaseRenew.lua")));
            renewScript.setResultType(Long.class);

            releaseScript = new DefaultRedisScript<>();
            releaseScript.setScriptSource(new ResourceScriptSource(
                    new ClassPathResource("lua/snowflakeLeaseRelease.lua")));
            releaseScript.setResultType(Long.class);

        } catch (Exception e) {
            // 脚本加载失败必须直接启动失败：不能降级成 assignScript 为 null 后静默走另一套分配算法。
            throw new IllegalStateException("Failed to init snowflake redis scripts", e);
        }
    }

    /**
     * 获取 WorkId 与 DataCenterId。
     * <p>
     * <b>只走租约，失败即启动失败</b>。不能回退到另一套 {@code snowflake_work_id} /
     * {@code snowflake_data_center_id} 自增：那套完全不读 {@code snowflake:slots:lease}，
     * 两个命名空间互不知情，实例 A 持 slot=5、实例 B 回退拿到 workId=5，
     * 同毫秒同 sequence 就是重复 ID。宁可起不来，也不要带着可能碰撞的 workerId 发号。
     *
     * @return 本实例租到的 workId 与 dataCenterId
     * @throws IllegalStateException 租约脚本未加载，或 Redis 不可用/槽位耗尽导致无法申请租约
     */
    public WorkDataCenterId getWorkAndDataCenterId() {
        WorkDataCenterId leaseResult = tryAssignLease();
        if (leaseResult != null && leaseResult.getWorkId() != null) {
            return leaseResult;
        }
        if (assignScript == null) {
            throw new IllegalStateException("[snowflake-lease] 租约脚本未加载，拒绝以可能碰撞的 workerId 启动 instanceId="
                    + instanceId);
        }
        throw new IllegalStateException("[snowflake-lease] 无法获取 workerId 租约（Redis 不可用或槽位耗尽），"
                + "拒绝启动以避免 ID 碰撞 instanceId=" + instanceId);
    }

    /**
     * 向 Redis 申请一个互斥槽位，并换算成 workId/dataCenterId。
     * <p>
     * 换算关系固定为 {@code workId = slot % 32}、{@code dataCenterId = slot / 32}，
     * 1024 个槽位正好覆盖 32×32。返回 null 表示本轮没拿到（槽位耗尽或 Redis 异常），
     * 由 {@link #getWorkAndDataCenterId()} 转成启动失败——不能退回随机 ID，否则会与其它实例碰撞。
     */
    private WorkDataCenterId tryAssignLease() {
        if (assignScript == null) {
            return null;
        }
        try {
            Long slot = stringRedisTemplate.execute(
                    assignScript,
                    Collections.singletonList(LEASE_KEY),
                    instanceId,
                    String.valueOf(System.currentTimeMillis()),
                    String.valueOf(LEASE_TTL_MS),
                    String.valueOf(TOTAL_SLOTS));

            if (slot != null && slot >= 0 && slot < TOTAL_SLOTS) {
                this.assignedSlot = slot.intValue();
                long workId = slot % 32;
                long dataCenterId = slot / 32;
                log.info("[snowflake-lease] Successfully acquired slot={} (workId={}, dataCenterId={}) for instance={}",
                        slot, workId, dataCenterId, instanceId);
                startHeartbeat();

                WorkDataCenterId result = new WorkDataCenterId();
                result.setWorkId(workId);
                result.setDataCenterId(dataCenterId);
                return result;
            } else {
                log.warn("[snowflake-lease] No available lease slots (result={}) for instance={}", slot, instanceId);
            }
        } catch (Exception e) {
            log.error("[snowflake-lease] Error acquiring lease for instance=" + instanceId, e);
        }
        return null;
    }

    /**
     * 启动续约心跳，幂等：已有存活线程时直接返回，重复调用不会叠加出多个定时任务。
     * <p>
     * daemon + 单线程：进程退出时不需要等它结束；{@code scheduleWithFixedDelay}
     * 保证上一次续约完成后才排下一次，Redis 变慢时不会堆积并发续约。
     */
    private synchronized void startHeartbeat() {
        if (heartbeatExecutor != null && !heartbeatExecutor.isShutdown()) {
            return;
        }
        heartbeatExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "snowflake-lease-heartbeat");
            thread.setDaemon(true);
            return thread;
        });
        heartbeatExecutor.scheduleWithFixedDelay(
                this::renewLease,
                RENEW_INTERVAL_MS,
                RENEW_INTERVAL_MS,
                TimeUnit.MILLISECONDS);
    }

    /**
     * 续约当前槽位，由心跳线程周期调用（健康检查只读 {@link #isLeaseHealthy()}，不会触发续约）。
     * <p>
     * false 不会让实例立刻停发号：Redis 抖动与「租约真被回收」在单次调用上无法区分，
     * 停服与否交给 {@link #isLeaseHealthy()} 按连续失败次数判断。
     *
     * @return true=租约仍属于本实例；false=尚未申请到槽位，或续约失败（槽位可能已被别人接管）
     */
    public boolean renewLease() {
        if (assignedSlot < 0 || renewScript == null) {
            return false;
        }
        try {
            Long success = stringRedisTemplate.execute(
                    renewScript,
                    Collections.singletonList(LEASE_KEY),
                    String.valueOf(assignedSlot),
                    instanceId,
                    String.valueOf(System.currentTimeMillis()),
                    String.valueOf(LEASE_TTL_MS));
            if (success != null && success == 1L) {
                log.debug("[snowflake-lease] Renewed lease for slot={}", assignedSlot);
                renewFailureCount.set(0);
                return true;
            } else {
                int failures = renewFailureCount.incrementAndGet();
                log.error("[snowflake-lease] Failed to renew lease for slot={}, lease may have been reclaimed (consecutive failures={})",
                        assignedSlot, failures);
                if (failures >= RENEW_FAILURE_ALERT_THRESHOLD) {
                    // 连续失败：租约大概率已被抢占，本实例仍在用旧 workId 发号，存在 ID 碰撞风险。
                    log.error("[snowflake-lease][CRITICAL] Lease for slot={} lost after {} consecutive renew failures. "
                            + "This instance (instanceId={}) is still generating IDs with workId={}/dataCenterId={}, "
                            + "which may collide with the new holder of the slot. Restart this instance or evict it via health check immediately.",
                            assignedSlot, failures, instanceId, assignedSlot % 32, assignedSlot / 32);
                }
                return false;
            }
        } catch (Exception e) {
            int failures = renewFailureCount.incrementAndGet();
            log.error("[snowflake-lease] Exception during renew lease for slot=" + assignedSlot
                    + " (consecutive failures=" + failures + ")", e);
            if (failures >= RENEW_FAILURE_ALERT_THRESHOLD) {
                log.error("[snowflake-lease][CRITICAL] Renew lease exception threshold reached for slot={}, instanceId={}",
                        assignedSlot, instanceId);
            }
            return false;
        }
    }

    /**
     * 租约健康状态：仅当已申请到槽位且未出现连续续约失败时视为健康。
     * 供 Spring Boot Actuator / 自定义健康检查把「租约丢失」暴露为不健康状态，便于摘除流量。
     */
    public boolean isLeaseHealthy() {
        return assignedSlot >= 0 && renewFailureCount.get() < RENEW_FAILURE_ALERT_THRESHOLD;
    }

    /**
     * 释放当前槽位租约（脚本校验 instanceId 归属后删除），并重置本地槽位记录。
     * <p>
     * 尚未申请槽位或脚本未加载时返回 false；异常只记日志并返回 false。
     *
     * @return true 表示租约确由本实例持有并已释放
     */
    public boolean releaseLease() {
        if (assignedSlot < 0 || releaseScript == null) {
            return false;
        }
        try {
            Long success = stringRedisTemplate.execute(
                    releaseScript,
                    Collections.singletonList(LEASE_KEY),
                    String.valueOf(assignedSlot),
                    instanceId);
            log.info("[snowflake-lease] Released slot={} with result={}", assignedSlot, success);
            assignedSlot = -1;
            return success != null && success == 1L;
        } catch (Exception e) {
            log.error("[snowflake-lease] Exception releasing lease for slot=" + assignedSlot, e);
            return false;
        }
    }

    /**
     * 当前实例已分配的槽位，未分配时为 -1。
     */
    public int getAssignedSlot() {
        return assignedSlot;
    }

    /**
     * 当前实例标识（默认随机 UUID）。
     */
    public String getInstanceId() {
        return instanceId;
    }

    /**
     * 停机钩子：停止续约心跳线程并释放槽位租约。
     */
    @Override
    public synchronized void destroy() {
        if (heartbeatExecutor != null) {
            heartbeatExecutor.shutdownNow();
            heartbeatExecutor = null;
        }
        releaseLease();
    }
}
