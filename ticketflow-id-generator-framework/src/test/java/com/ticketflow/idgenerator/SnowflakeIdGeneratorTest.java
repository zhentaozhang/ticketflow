package com.ticketflow.idgenerator;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 雪花 ID 生成器测试：位布局、同毫秒唯一性、基因订单号不污染 worker/dataCenter 位、序列耗尽等待与时钟回拨异常。
 */
class SnowflakeIdGeneratorTest {

    private static final long WORKER_ID = 1L;
    private static final long DATA_CENTER_ID = 2L;
    private static final long USER_ID = 123456789L;
    private static final long BASE_MS = 1700000000000L;

    static class FixedClockSnowflakeIdGenerator extends SnowflakeIdGenerator {

        long currentMs = BASE_MS;

        /**
         * 固定序列起点保证测试确定性；设为 null 时使用真实随机（仅分布类测试使用）
         */
        Long fixedSequence = 1L;

        FixedClockSnowflakeIdGenerator(WorkDataCenterId workDataCenterId) {
            super(workDataCenterId);
        }

        @Override
        protected long timeGen() {
            return currentMs;
        }

        @Override
        protected long initialSequence() {
            return fixedSequence == null ? super.initialSequence() : fixedSequence;
        }
    }

    private FixedClockSnowflakeIdGenerator newFixedGenerator(long workId, long dataCenterId) {
        WorkDataCenterId workDataCenterId = new WorkDataCenterId();
        workDataCenterId.setWorkId(workId);
        workDataCenterId.setDataCenterId(dataCenterId);
        return new FixedClockSnowflakeIdGenerator(workDataCenterId);
    }

    @Test
    void nextId_bitLayout_matchesConfig() {
        FixedClockSnowflakeIdGenerator generator = newFixedGenerator(WORKER_ID, DATA_CENTER_ID);
        for (int i = 0; i < 1000; i++) {
            long id = generator.nextId();
            assertEquals(WORKER_ID, (id >> 12) & 0x1F, "workerId bits polluted");
            assertEquals(DATA_CENTER_ID, (id >> 17) & 0x1F, "datacenterId bits polluted");
        }
    }

    @Test
    void nextId_unique_withinSameMillisecond() {
        FixedClockSnowflakeIdGenerator generator = newFixedGenerator(WORKER_ID, DATA_CENTER_ID);
        Set<Long> ids = new HashSet<>();
        for (int i = 0; i < 4000; i++) {
            ids.add(generator.nextId());
        }
        assertEquals(4000, ids.size());
    }

    @Test
    void getOrderNumber_geneBits_keepWorkerAndDatacenterIntact() {
        FixedClockSnowflakeIdGenerator generator = newFixedGenerator(WORKER_ID, DATA_CENTER_ID);
        for (int i = 0; i < 10000; i++) {
            if (i % 60 == 0) {
                generator.currentMs++;
            }
            long orderNumber = generator.getOrderNumber(USER_ID);
            assertEquals(WORKER_ID, (orderNumber >> 12) & 0x1F, "gene sequence polluted workerId bits");
            assertEquals(DATA_CENTER_ID, (orderNumber >> 17) & 0x1F, "gene sequence polluted datacenterId bits");
            assertEquals(USER_ID & 0x3F, orderNumber & 0x3F, "gene bits mismatch");
        }
    }

    @Test
    void getOrderNumber_unique_acrossBulk() {
        FixedClockSnowflakeIdGenerator generator = newFixedGenerator(WORKER_ID, DATA_CENTER_ID);
        Set<Long> orderNumbers = new HashSet<>();
        for (int i = 0; i < 10000; i++) {
            if (i % 60 == 0) {
                generator.currentMs++;
            }
            orderNumbers.add(generator.getOrderNumber(USER_ID));
        }
        assertEquals(10000, orderNumbers.size());
    }

    @Test
    void getOrderNumber_sequenceExhausted_waitsForNextMillisecond() {
        FixedClockSnowflakeIdGenerator generator = newFixedGenerator(WORKER_ID, DATA_CENTER_ID);
        // 固定起点 1:同一毫秒可生成 sequence=1..63 共 63 个唯一订单号
        Set<Long> orderNumbers = new HashSet<>();
        for (int i = 0; i < 63; i++) {
            orderNumbers.add(generator.getOrderNumber(USER_ID));
        }
        assertEquals(63, orderNumbers.size(), "63 values in one millisecond");
        // 序列耗尽后等待下一毫秒,序列重置并生成全新订单号
        generator.currentMs++;
        assertTrue(orderNumbers.add(generator.getOrderNumber(USER_ID)), "exhausted sequence reused");
        assertEquals(64, orderNumbers.size());
    }

    @Test
    void nextId_lowTraffic_geneCoversMostCombinations() {
        // 低流量场景:每毫秒仅生成一条 userId(sequence 每次取随机起点)。
        // 起点必须取 [1,64)：只取 {1,2} 会让 userId 低 6 位只落两个值，
        // 2库4表仅命中 3/8 分片；扩展后 1024 条样本应覆盖绝大多数基因组合
        FixedClockSnowflakeIdGenerator generator = newFixedGenerator(WORKER_ID, DATA_CENTER_ID);
        generator.fixedSequence = null;
        Set<Long> genes = new HashSet<>();
        for (int i = 0; i < 1024; i++) {
            generator.currentMs = BASE_MS + i;
            genes.add(generator.nextId() & 0x3F);
        }
        assertTrue(genes.size() >= 60, "low-traffic gene coverage too low: " + genes.size());
    }

    @Test
    void constructor_missingWorkDataCenterId_throwsIllegalArgumentException() {
        assertThrows(IllegalArgumentException.class, () -> new FixedClockSnowflakeIdGenerator(null));
        assertThrows(IllegalArgumentException.class, () -> new FixedClockSnowflakeIdGenerator(new WorkDataCenterId()));
    }

    @Test
    void nextId_clockMovesBackwardsBeyondTolerance_throwsClockBackwardsException() {
        FixedClockSnowflakeIdGenerator generator = newFixedGenerator(WORKER_ID, DATA_CENTER_ID);
        generator.nextId();
        generator.currentMs -= 10L;

        ClockBackwardsException ex = assertThrows(ClockBackwardsException.class, generator::nextId);
        assertEquals(10L, ex.getOffsetMillis());
    }

    @Test
    void constructor_maxWorkerId_sequenceNeverPollutesWorkerBits() {
        FixedClockSnowflakeIdGenerator generator = newFixedGenerator(31L, 0L);
        for (int i = 0; i < 10000; i++) {
            if (i % 60 == 0) {
                generator.currentMs++;
            }
            long orderNumber = generator.getOrderNumber(USER_ID);
            assertEquals(31L, (orderNumber >> 12) & 0x1F, "workerId 31 polluted by sequence");
        }
    }
}
