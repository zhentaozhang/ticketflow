package com.ticketflow.idgenerator;

import cn.hutool.core.date.SystemClock;

import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/**
 * 雪花算法ID生成器。基于Twitter Snowflake算法的分布式唯一ID生成实现，
 * 由时间戳+workId+dataCenterId+序列号组成64位Long。
 */
public class SnowflakeIdGenerator implements UidGenerator {

    /** Snowflake 起始纪元（2010-11-04）。 */
    private static final long BASIS_TIME = 1288834974657L;

    // 位宽与移位量是算法常量，与实例无关：每个实例各存一份既浪费对象头，
    // 也让「同进程内两个生成器用不同位宽」这种错误配置变得可能。
    private static final long WORKER_ID_BITS = 5L;
    private static final long DATACENTER_ID_BITS = 5L;
    private static final long MAX_WORKER_ID = -1L ^ (-1L << WORKER_ID_BITS);
    private static final long MAX_DATACENTER_ID = -1L ^ (-1L << DATACENTER_ID_BITS);

    private static final long SEQUENCE_BITS = 12L;
    private static final long WORKER_ID_SHIFT = SEQUENCE_BITS;
    private static final long DATACENTER_ID_SHIFT = SEQUENCE_BITS + WORKER_ID_BITS;

    private static final long TIMESTAMP_LEFT_SHIFT = SEQUENCE_BITS + WORKER_ID_BITS + DATACENTER_ID_BITS;
    private static final long SEQUENCE_MASK = -1L ^ (-1L << SEQUENCE_BITS);

    private final long workerId;


    private final long datacenterId;

    private long sequence = 0L;

    private long lastTimestamp = -1L;

    public SnowflakeIdGenerator(WorkDataCenterId workDataCenterId) {
        this(requireValid(workDataCenterId), true);
    }

    private SnowflakeIdGenerator(WorkDataCenterId workDataCenterId, boolean validated) {
        this.workerId = workDataCenterId.getWorkId();
        this.datacenterId = workDataCenterId.getDataCenterId();
    }

    private static WorkDataCenterId requireValid(WorkDataCenterId workDataCenterId) {
        if (Objects.isNull(workDataCenterId)
                || Objects.isNull(workDataCenterId.getDataCenterId())
                || Objects.isNull(workDataCenterId.getWorkId())) {
            throw new IllegalArgumentException(
                    "workDataCenterId, dataCenterId and workId must not be null");
        }
        return workDataCenterId;
    }

    private static final long GENE_SEQUENCE_MASK = (1L << 6) - 1;

    /**
     * 标准雪花路径的基准值（12 位序列，4096/ms）。
     * <p>
     * 回拨 ≤5ms 时短暂等待后重取时间，仍落后才抛 {@link ClockBackwardsException}；
     * 超过 5ms 直接抛出——调用方不得吞掉异常继续发号，否则同一毫秒的序列会重复。
     *
     * @return 已处理回拨后的当前毫秒时间戳
     */
    public long getBase() {
        return getBase(SEQUENCE_MASK);
    }

    /**
     * 时钟回拨处理 + 序列号自增。序列掩码由调用方决定：
     * 标准雪花用 12 位（4096/ms），基因法订单号必须用 6 位（64/ms），
     * 否则 sequence 左移 6 位后会覆盖 workerId/dataCenterId 位段，破坏订单号唯一性。
     */
    private long getBase(long sequenceMask) {
        int five = 5;
        long timestamp = timeGen();
        // 闰秒 / 轻微时钟回拨（<= 5ms）：在持有 synchronized 锁期间用 LockSupport.parkNanos 等待时钟追平。
        // 严禁调用 Object.wait(...)：wait 会释放当前实例锁，导致其他并发线程在回拨未恢复时冲进临界区改写 lastTimestamp/sequence。
        if (timestamp < lastTimestamp) {
            long offset = lastTimestamp - timestamp;
            if (offset <= five) {
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(offset << 1));
                timestamp = timeGen();
                if (timestamp < lastTimestamp) {
                    throw new ClockBackwardsException(offset);
                }
            } else {
                throw new ClockBackwardsException(offset);
            }
        }

        if (lastTimestamp == timestamp) {
            // 相同毫秒内，序列号自增；耗尽（或继承自其他掩码的高值）则等待下一毫秒
            if (sequence >= sequenceMask) {
                timestamp = tilNextMillis(lastTimestamp);
            } else {
                sequence = (sequence + 1) & sequenceMask;
            }
        } else {
            // 不同毫秒内,序列号从 [1,64) 随机起点。
            // 扩展为 64 个起点:低流量时覆盖的基因组合从 2 种增至 63 种,
            // 缓解低 6 位基因(分库分表索引)在冷启动阶段的分布热点
            sequence = initialSequence();
        }

        lastTimestamp = timestamp;

        return timestamp;
    }

    /**
     * 生成 64 位雪花 ID（同 {@link #nextId()}，供 {@link UidGenerator} 统一入口调用）。
     */
    @Override
    public long getUid() {
        return nextId();
    }

    /**
     * 生成标准雪花 ID：{@code [时间戳偏移][dataCenterId 5位][workerId 5位][sequence 12位]}。
     * <p>
     * 同步方法；时钟回拨处理见 {@link #getBase()}。
     *
     * @return 64 位唯一 ID
     */
    public synchronized long nextId() {
        long timestamp = getBase();

        return ((timestamp - BASIS_TIME) << TIMESTAMP_LEFT_SHIFT)
                | (datacenterId << DATACENTER_ID_SHIFT)
                | (workerId << WORKER_ID_SHIFT)
                | sequence;
    }

    /**
     * 生成带基因位的订单编号：固定预留 6 位基因位，扩容时只改分片配置，不改生成逻辑。
     * <p>
     * 基因位分配（6 位最多 64 种组合）：
     * - 当前：2 库 × 8 表 = 16 种组合
     * - 最大支持：8 库 × 8 表 = 64 种组合
     * <p>
     * 订单号结构：[时间戳][数据中心ID][机器ID][序列号左移6位][userId 后6位]
     *
     * @param userId 用户ID
     * @return 订单编号
     */
    public synchronized long getOrderNumber(long userId) {
        // 基因法序列掩码必须与基因位宽一致（6 位 = 64/ms），
        // 超出会覆盖 workerId/dataCenterId 位段导致订单号碰撞
        long timestamp = getBase(GENE_SEQUENCE_MASK);

        // 固定预留6位基因位，支持未来扩容
        // 6位 = 可支持最大 2^6 = 64 种分片组合（8库8表）
        long fixedGeneLength = 6L;

        long geneMask = (1L << fixedGeneLength) - 1;
        long userGene = userId & geneMask;

        // 结构：[时间戳][数据中心ID][机器ID][序列号左移6位][基因6位]
        return ((timestamp - BASIS_TIME) << TIMESTAMP_LEFT_SHIFT)
                | (datacenterId << DATACENTER_ID_SHIFT)
                | (workerId << WORKER_ID_SHIFT)
                | (sequence << fixedGeneLength)
                | userGene;
    }

    /**
     * 新毫秒的序列号随机起点。
     * 独立方法便于测试覆写固定值（如全 1/全 0 验证序列号边界）
     *
     * @return [1, 64) 的随机数，覆盖 6 位基因序列全部取值
     */
    protected long initialSequence() {
        return ThreadLocalRandom.current().nextLong(1, 64);
    }

    protected long tilNextMillis(long lastTimestamp) {
        long timestamp = timeGen();
        while (timestamp <= lastTimestamp) {
            timestamp = timeGen();
        }
        return timestamp;
    }

    protected long timeGen() {
        return SystemClock.now();
    }
}