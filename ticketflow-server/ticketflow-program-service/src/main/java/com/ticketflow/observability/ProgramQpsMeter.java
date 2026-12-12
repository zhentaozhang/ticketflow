package com.ticketflow.observability;

import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * 按节目统计下单 QPS，用于「单 slot 是否被打满」的容量决策。
 * <p>
 * <b>为什么不能直接给 Counter 打 programId 标签</b>：节目 id 是无界标签，
 * 每个节目一条时间线，几万个节目就能把 Prometheus 撑爆——这也是项目里其它指标
 * 刻意不带 programId 的原因（定位靠 DISCARD_ORDER 记录，不靠标签）。
 * <p>
 * <b>做法</b>：进程内先按 programId 累加，每 15 秒取当前窗口的 top-N 暴露成标签，
 * 其余归入 {@code other}。标签基数被硬性封在 N+1 个，同时又能回答
 * 「是不是某一个节目把单个分片打满了」。
 * <p>
 * 为什么是 top-N 而不是分桶：要回答的是"热点节目是否持续打满一个 slot"，
 * 需要知道具体是哪个节目；分桶只能告诉你"有热点"，无法定位。
 */
@Slf4j
@Component
public class ProgramQpsMeter {

    /** 暴露成标签的节目数上限。N+1 个时间线，与集群规模无关。 */
    private static final int TOP_N = 20;

    /** 窗口长度：15 秒，与常见 scrape 间隔同量级，避免采到"半个窗口"。 */
    private static final long WINDOW_MILLIS = 15_000L;

    private final ObjectProvider<MeterRegistry> meterRegistryProvider;

    /** programId → 本窗口累计请求数。 */
    private final Map<Long, LongAdder> windowCounts = new ConcurrentHashMap<>();

    private volatile long windowStartMillis = System.currentTimeMillis();

    public ProgramQpsMeter(ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this.meterRegistryProvider = meterRegistryProvider;
    }

    /**
     * 记一次该节目的下单请求。纯内存操作（一次 map 查找 + 原子加），可以放在请求主路径上。
     */
    public void record(Long programId) {
        if (programId == null) {
            return;
        }
        windowCounts.computeIfAbsent(programId, ignored -> new LongAdder()).increment();
    }

    /**
     * 每 15 秒结算一次窗口：top-N 的节目按真实 id 打点，其余计入 other。
     * <p>
     * 结算后清空窗口。用 {@code @Scheduled} 而不是定时线程池：这个任务极轻
     * （最多几十次 counter.increment），不值得单开线程。
     */
    @Scheduled(fixedDelay = WINDOW_MILLIS)
    public void flushWindow() {
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        long now = System.currentTimeMillis();
        long elapsedMillis = Math.max(1L, now - windowStartMillis);
        windowStartMillis = now;

        Map<Long, LongAdder> snapshot = new ConcurrentHashMap<>(windowCounts);
        windowCounts.clear();
        if (snapshot.isEmpty()) {
            return;
        }
        if (registry == null) {
            // 没有 registry 时仍然要清空窗口，否则 map 会无限增长
            return;
        }
        List<Map.Entry<Long, LongAdder>> entries = new ArrayList<>(snapshot.entrySet());
        entries.sort(Comparator.comparingLong((Map.Entry<Long, LongAdder> e) -> e.getValue().sum()).reversed());

        double seconds = elapsedMillis / 1000.0D;
        long otherCount = 0L;
        for (int i = 0; i < entries.size(); i++) {
            long count = entries.get(i).getValue().sum();
            if (i < TOP_N) {
                // 直接以"本窗口的速率"作为增量：counter 单调递增，下游用 rate() 得到的仍是 QPS
                registry.counter(Metrics.PROGRAM_SLOT_QPS,
                        Metrics.PROGRAM, String.valueOf(entries.get(i).getKey())).increment(count);
            } else {
                otherCount += count;
            }
        }
        if (otherCount > 0L) {
            registry.counter(Metrics.PROGRAM_SLOT_QPS,
                    Metrics.PROGRAM, Metrics.PROGRAM_OTHER).increment(otherCount);
        }
        log.debug("节目 QPS 窗口结算 windowSeconds : {} programs : {} otherCount : {}",
                seconds, entries.size(), otherCount);
    }
}
