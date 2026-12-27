package com.ticketflow.program.concurrency;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * 进程内轻量级滑动窗口热 Key 探测器（HotKey Detector）。
 * <p>
 * 解决大促突发流量下超热点数据无法实时感知的难题：
 * 基于时间片分桶（Sliding Window Buckets）与 LongAdder 无锁计数，
 * 高性能实时统计最近滑动窗口内各 Key 的访问频次。
 * 当某 Key 访问量达到热点阈值时自动打标为热 Key，驱动多级缓存自适应保护与动态晋升。
 * <p>
 * 参数（窗口时长 / 桶数量 / 热 Key 阈值）构造后不可变：
 * 桶的宽度由前两者一次性算好，运行期改窗口只会让已统计的桶错位，
 * 阈值也一样——判定标准在运行中被改掉，前面的判定结果就失去意义。
 * 需要不同参数的探测器，直接 new 一个新的（对象很轻，只有一个 Map）。
 */
public final class HotKeyDetector {

    /**
     * 默认滑动窗口时长（毫秒，默认 1 秒）
     */
    private static final long DEFAULT_WINDOW_SIZE_MS = 1000L;

    /**
     * 默认时间桶数量（默认 5 个桶，每个桶 200ms）
     */
    private static final int DEFAULT_BUCKET_COUNT = 5;

    /**
     * 默认判定为热 Key 的滑动窗口内访问量阈值（默认 200 次/秒）
     */
    private static final long DEFAULT_HOT_THRESHOLD = 200L;

    /**
     * 统计容器最大 Key 数量上限：防止恶意随机 ID 遍历导致 keyWindows 无界膨胀 OOM
     */
    private static final int MAX_TRACKED_KEYS = 10000;

    private final long windowSizeMs;

    private final int bucketCount;

    private final long hotThreshold;

    private final long bucketSizeMs;

    /**
     * 各 Key 的滑动窗口统计容器
     */
    private final ConcurrentHashMap<String, KeyWindow> keyWindows = new ConcurrentHashMap<>();

    public HotKeyDetector() {
        this(DEFAULT_WINDOW_SIZE_MS, DEFAULT_BUCKET_COUNT, DEFAULT_HOT_THRESHOLD);
    }

    public HotKeyDetector(long windowSizeMs, int bucketCount, long hotThreshold) {
        if (windowSizeMs <= 0 || bucketCount <= 0 || hotThreshold <= 0) {
            throw new IllegalArgumentException("windowSizeMs, bucketCount and hotThreshold must be positive");
        }
        this.windowSizeMs = windowSizeMs;
        this.bucketCount = bucketCount;
        this.hotThreshold = hotThreshold;
        this.bucketSizeMs = Math.max(1, windowSizeMs / bucketCount);
    }

    /**
     * 滑动窗口时长（毫秒），构造后不可变。
     */
    public long getWindowSizeMs() {
        return windowSizeMs;
    }

    /**
     * 时间桶数量，构造后不可变。
     */
    public int getBucketCount() {
        return bucketCount;
    }

    /**
     * 判定为热 Key 的窗口内访问量阈值，构造后不可变。
     */
    public long getHotThreshold() {
        return hotThreshold;
    }

    /**
     * 记录一次 key 访问，并返回当前 key 是否已达到热 Key 阈值
     *
     * @param key 业务唯一标识（如 programId）
     * @return true=已成为热 Key, false=未达阈值
     */
    public boolean recordAndCheck(String key) {
        return recordAndCheck(key, 1L);
    }

    /**
     * 记录指定增量访问，并返回是否为热 Key
     *
     * @param key   业务唯一标识
     * @param count 访问次数增量
     * @return true=已成为热 Key, false=未达阈值
     */
    public boolean recordAndCheck(String key, long count) {
        Objects.requireNonNull(key, "Key must not be null");
        long now = System.currentTimeMillis();
        KeyWindow window = keyWindows.get(key);
        if (window == null) {
            if (keyWindows.size() >= MAX_TRACKED_KEYS) {
                // 容量满了绝不能整体 clear：那恰好发生在"被随机 key 打满"的时候，
                // 清空等于把真实热 key 的统计一起归零，攻击者只要刷满一次就能让热 key 判定失效。
                // 达上限后探测器降级为「只观测已跟踪 key」：新 key 不接纳，也不再返回"热"。
                return false;
            }
            window = keyWindows.computeIfAbsent(key, k -> new KeyWindow(bucketCount, bucketSizeMs));
        }
        long total = window.addAndSum(now, count, windowSizeMs);
        return total >= hotThreshold;
    }

    /**
     * 判断指定 key 当前是否为热 Key（只读查询最近窗口访问量，不累加）
     *
     * @param key 业务标识
     * @return true=热 Key, false=普通 Key
     */
    public boolean isHot(String key) {
        if (key == null) {
            return false;
        }
        KeyWindow window = keyWindows.get(key);
        if (window == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        return window.sum(now, windowSizeMs) >= hotThreshold;
    }

    /**
     * 单个 Key 的环形时间桶统计窗口
     */
    private static class KeyWindow {
        private final int bucketCount;
        private final long bucketSizeMs;
        private final Bucket[] buckets;

        KeyWindow(int bucketCount, long bucketSizeMs) {
            this.bucketCount = bucketCount;
            this.bucketSizeMs = bucketSizeMs;
            this.buckets = new Bucket[bucketCount];
            for (int i = 0; i < bucketCount; i++) {
                buckets[i] = new Bucket();
            }
        }

        synchronized long addAndSum(long now, long count, long windowSizeMs) {
            long bucketTime = now - (now % bucketSizeMs);
            int idx = (int) ((bucketTime / bucketSizeMs) % bucketCount);
            if (idx < 0) {
                idx = -idx;
            }

            Bucket bucket = buckets[idx];
            if (bucket.startTime != bucketTime) {
                // 时间桶过期重置
                bucket.startTime = bucketTime;
                bucket.adder.reset();
            }
            bucket.adder.add(count);

            return calculateSum(now, windowSizeMs);
        }

        synchronized long sum(long now, long windowSizeMs) {
            return calculateSum(now, windowSizeMs);
        }

        private long calculateSum(long now, long windowSizeMs) {
            long sum = 0L;
            long expireBoundary = now - windowSizeMs;
            for (Bucket b : buckets) {
                if (b.startTime > expireBoundary) {
                    sum += b.adder.sum();
                }
            }
            return sum;
        }
    }

    private static class Bucket {
        volatile long startTime = -1L;
        final LongAdder adder = new LongAdder();
    }
}