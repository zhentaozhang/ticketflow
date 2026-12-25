package com.ticketflow.program.service.program;

import com.ticketflow.program.service.inventory.ProgramInventoryService;

import com.ticketflow.program.dto.AreaGetDto;
import com.ticketflow.program.entity.Program;
import com.ticketflow.program.mapper.ProgramMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.program.cache.local.LocalCacheProgram;
import com.ticketflow.program.concurrency.HotKeyDetector;
import com.ticketflow.redisson.util.ServiceLockTool;
import com.ticketflow.program.vo.AreaVo;
import com.ticketflow.program.vo.ProgramVo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.ticketflow.program.mapper.ProgramGroupMapper;
import com.ticketflow.program.mapper.ProgramShowTimeMapper;
import com.ticketflow.program.mapper.ProgramCategoryMapper;
import com.ticketflow.program.mapper.TicketCategoryMapper;
import com.ticketflow.program.mapper.SeatMapper;
import com.ticketflow.contract.client.UserClient;
import com.ticketflow.contract.client.OrderClient;
import com.ticketflow.program.search.ProgramEs;
import com.ticketflow.program.cache.local.LocalCacheProgramGroup;
import com.ticketflow.program.cache.local.LocalCacheProgramCategory;
import com.ticketflow.program.cache.local.LocalCacheProgramShowTime;
import com.ticketflow.program.cache.local.LocalCacheTicketCategory;
import com.ticketflow.composite.CompositeContainer;
import com.ticketflow.redis.stream.RedisStreamPushHandler;

/**
 * 节目服务端到端并发与弹性基准测试（Concurrency & Resiliency Benchmark Test）。
 * <p>
 * 严密验证：
 * 1. 瞬时并发洪峰下 SingleFlight 请求合并器将底层回源彻底收敛到单次，杜绝缓存击穿与雪崩；
 * 2. 突发流量脉冲下 HotKeyDetector 滑动窗口无锁探针毫秒级识别热 Key 并自适应晋升；
 * 3. 并发安全性与高压下数据一致性。
 */
class ProgramServiceConcurrencyResiliencyTest {

    private ProgramService programService;
    private ProgramMapper programMapper;
    private RedisCache redisCache;
    private LocalCacheProgram localCacheProgram;
    private ServiceLockTool serviceLockTool;
    private AreaService areaService;
    private RLock lock;

    @BeforeEach
    void setUp() {
        programMapper = mock(ProgramMapper.class);
        redisCache = mock(RedisCache.class);
        localCacheProgram = mock(LocalCacheProgram.class);
        serviceLockTool = mock(ServiceLockTool.class);
        areaService = mock(AreaService.class);
        lock = mock(RLock.class);

        when(serviceLockTool.getLock(any(), anyString(), any(String[].class))).thenReturn(lock);
        when(serviceLockTool.tryLock(any(RLock.class), anyString())).thenReturn(true);
        when(lock.isHeldByCurrentThread()).thenReturn(true);

        AreaVo areaVo = new AreaVo();
        areaVo.setId(1L);
        areaVo.setName("北京");
        when(areaService.getById(any(AreaGetDto.class))).thenReturn(areaVo);

        LocalCacheProgramGroup localCacheProgramGroup = mock(LocalCacheProgramGroup.class);
        LocalCacheProgramShowTime localCacheProgramShowTime = mock(LocalCacheProgramShowTime.class);
        LocalCacheTicketCategory localCacheTicketCategory = mock(LocalCacheTicketCategory.class);
        TicketCategoryMapper ticketCategoryMapper = mock(TicketCategoryMapper.class);
        SeatMapper seatMapper = mock(SeatMapper.class);
        ProgramCacheInvalidationService cacheInvalidationService = new ProgramCacheInvalidationService(
                programMapper, ticketCategoryMapper, seatMapper, redisCache,
                mock(RedisStreamPushHandler.class), localCacheProgram, localCacheProgramGroup,
                localCacheProgramShowTime, localCacheTicketCategory,
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
        ProgramInventoryService inventoryService = new ProgramInventoryService(
                seatMapper, ticketCategoryMapper,
                mock(com.ticketflow.program.mapper.OrderLockRecordMapper.class), redisCache);
        programService = new ProgramService(programMapper, mock(ProgramGroupMapper.class),
                mock(ProgramShowTimeMapper.class), mock(ProgramCategoryMapper.class), ticketCategoryMapper,
                areaService,
                mock(UserClient.class), mock(OrderClient.class), redisCache, mock(ProgramShowTimeService.class),
                mock(TicketCategoryService.class), mock(ProgramCategoryService.class), mock(ProgramEs.class),
                serviceLockTool, localCacheProgram, localCacheProgramGroup,
                mock(LocalCacheProgramCategory.class), mock(CompositeContainer.class), cacheInvalidationService,
                inventoryService);
    }

    @Test
    @DisplayName("高并发冷缓存击穿场景：50 个线程同时打同一个节目详情，底层加载严格收敛为 1 次")
    void testSingleFlightSuppressesCacheBreakdownUnderHighConcurrency() throws Exception {
        Long programId = 8888L;
        Program mockProgram = new Program();
        mockProgram.setId(programId);
        mockProgram.setAreaId(1L);
        mockProgram.setTitle("2026顶级世界巡回演唱会");

        // 模拟 Redis 查 key 未命中
        when(redisCache.get(any(RedisKeyBuild.class), eq(ProgramVo.class))).thenReturn(null);

        AtomicInteger dbLoadCount = new AtomicInteger(0);
        // 模拟查库有 50ms 延迟
        when(programMapper.selectById(programId)).thenAnswer(invocation -> {
            dbLoadCount.incrementAndGet();
            TimeUnit.MILLISECONDS.sleep(50);
            return mockProgram;
        });

        // 模拟 redisCache.get(key, class, supplier, timeout, unit) 当 miss 时执行 supplier.get()
        when(redisCache.get(any(RedisKeyBuild.class), eq(ProgramVo.class), any(), anyLong(), any()))
                .thenAnswer(invocation -> {
                    java.util.function.Supplier<ProgramVo> supplier = invocation.getArgument(2);
                    return supplier.get();
                });

        int concurrentThreads = 50;
        ExecutorService executor = Executors.newFixedThreadPool(concurrentThreads);
        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch endGate = new CountDownLatch(concurrentThreads);

        List<Future<ProgramVo>> futures = new ArrayList<>();
        for (int i = 0; i < concurrentThreads; i++) {
            futures.add(executor.submit(() -> {
                try {
                    startGate.await();
                    return programService.getById(programId, 3600L, TimeUnit.SECONDS);
                } finally {
                    endGate.countDown();
                }
            }));
        }

        // 枪响瞬间触发 50 个线程并发进入
        startGate.countDown();
        assertTrue(endGate.await(5, TimeUnit.SECONDS), "并发调用未在预期时间内完成");

        // 验证结果：所有 50 个并发线程拿到的都是一致且正确的数据
        for (Future<ProgramVo> future : futures) {
            ProgramVo vo = future.get();
            assertNotNull(vo);
            assertEquals(programId, vo.getId());
            assertEquals("2026顶级世界巡回演唱会", vo.getTitle());
            assertEquals("北京", vo.getAreaName());
        }

        // 核心断言：50 个高并发请求通过 SingleFlight 进程内单飞合并，底层 DB 回源只执行了 1 次！
        assertEquals(1, dbLoadCount.get(), "底层数据库加载次数必须被 SingleFlight 严格收敛为 1 次");
        executor.shutdown();
    }

    @Test
    @DisplayName("突发热点探测场景：短时间突发请求触发 HotKeyDetector 快速识别热点演出")
    void testHotKeyDetectorIdentifiesBurstHotProgram() {
        Long hotProgramId = 9999L;
        // 配置一个阈值为 10 的探测器（1秒窗口）
        HotKeyDetector detector = new HotKeyDetector(1000, 5, 10);

        String hotKey = "program:" + hotProgramId;
        for (int i = 0; i < 9; i++) {
            detector.recordAndCheck(hotKey);
        }
        // 尚未达到阈值 10
        assertFalse(detector.isHot(hotKey));

        // 第 10 次访问，达到阈值，瞬间打标为热 Key
        boolean isHotNow = detector.recordAndCheck(hotKey);
        assertTrue(isHotNow, "达到阈值后 recordAndCheck 必须返回 true");
        assertTrue(detector.isHot(hotKey), "达到阈值后 isHot 必须为 true");
    }
}
