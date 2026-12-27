package com.ticketflow.order.messaging.backpressure;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.atLeastOnce;

/**
 * Kafka 消费背压控制器测试：连接池活跃率/排队线程触发暂停与恢复、paused 状态微休眠、监听器缺失留痕。
 */
class BackpressureControllerTest {

    private DataSourcePoolMonitor monitor;
    private BackpressureController controller;
    private KafkaListenerEndpointRegistry registry;
    private MessageListenerContainer container;
    private MeterRegistry meterRegistry;

    @BeforeEach
    void setUp() {
        // 阈值是 @Value 注入的 volatile 字段，没有 setter：用测试注入点改，避免为测试在生产类上留可变入口
        monitor = new DataSourcePoolMonitor();
        ReflectionTestUtils.setField(monitor, "awaitingThreadsThreshold", 5);
        ReflectionTestUtils.setField(monitor, "saturationRatioThreshold", 0.80);
        ReflectionTestUtils.setField(monitor, "recoveryRatioThreshold", 0.50);

        registry = mock(KafkaListenerEndpointRegistry.class);
        container = mock(MessageListenerContainer.class);
        when(registry.getListenerContainer(BackpressureController.DEFAULT_LISTENER_ID))
                .thenReturn(container);

        meterRegistry = mock(MeterRegistry.class);
        when(meterRegistry.counter(anyString(), any(String[].class))).thenReturn(mock(Counter.class));

        controller = new BackpressureController(monitor);
        ReflectionTestUtils.setField(controller, "kafkaListenerEndpointRegistry", registry);
        ReflectionTestUtils.setField(controller, "meterRegistry", meterRegistry);
        ReflectionTestUtils.setField(controller, "throttleSleepMs", 10L);
    }

    @AfterEach
    void tearDown() {
        monitor.clearDataSources();
    }

    private HikariDataSource createMockHikariDataSource(String poolName, int maxPoolSize, int active, int awaiting) {
        HikariDataSource ds = mock(HikariDataSource.class);
        HikariPoolMXBean mxBean = mock(HikariPoolMXBean.class);
        when(ds.getPoolName()).thenReturn(poolName);
        when(ds.getMaximumPoolSize()).thenReturn(maxPoolSize);
        when(ds.getHikariPoolMXBean()).thenReturn(mxBean);
        when(mxBean.getActiveConnections()).thenReturn(active);
        when(mxBean.getThreadsAwaitingConnection()).thenReturn(awaiting);
        when(mxBean.getTotalConnections()).thenReturn(active);
        when(mxBean.getIdleConnections()).thenReturn(maxPoolSize - active);
        return ds;
    }

    @Test
    @DisplayName("连接池正常状态：未过载且已恢复")
    void testNormalPoolStatus() {
        HikariDataSource ds0 = createMockHikariDataSource("ds_0", 50, 10, 0);
        HikariDataSource ds1 = createMockHikariDataSource("ds_1", 50, 15, 0);
        monitor.registerDataSource(ds0);
        monitor.registerDataSource(ds1);

        assertFalse(monitor.isOverloaded());
        assertTrue(monitor.isRecovered());

        controller.checkAndAdjust();
        assertFalse(controller.isPaused());
        verify(container, never()).pause();
    }

    @Test
    @DisplayName("排队线程超限：触发过载并使 Kafka 消费端暂停")
    void testOverloadDueToAwaitingThreads() {
        // ds_1 排队数 6 >= 阈值 5
        HikariDataSource ds0 = createMockHikariDataSource("ds_0", 50, 10, 0);
        HikariDataSource ds1 = createMockHikariDataSource("ds_1", 50, 45, 6);
        monitor.registerDataSource(ds0);
        monitor.registerDataSource(ds1);

        assertTrue(monitor.isOverloaded());
        assertFalse(monitor.isRecovered());

        when(container.isPauseRequested()).thenReturn(false);
        controller.checkAndAdjust();

        assertTrue(controller.isPaused());
        verify(container).pause();
    }

    @Test
    @DisplayName("连接池活跃率超限：触发过载并使 Kafka 消费端暂停")
    void testOverloadDueToSaturationRatio() {
        // ds_0 活跃率 45/50 = 90% >= 阈值 80%
        HikariDataSource ds0 = createMockHikariDataSource("ds_0", 50, 45, 0);
        monitor.registerDataSource(ds0);

        assertTrue(monitor.isOverloaded());
        when(container.isPauseRequested()).thenReturn(false);
        controller.checkAndAdjust();

        assertTrue(controller.isPaused());
        verify(container).pause();
    }

    @Test
    @DisplayName("过载后压力恢复平稳：触发 resume 恢复消费拉取")
    void testRecoveryAndResume() {
        // 初始过载
        HikariDataSource ds0 = createMockHikariDataSource("ds_0", 50, 48, 8);
        monitor.registerDataSource(ds0);

        when(container.isPauseRequested()).thenReturn(false);
        controller.checkAndAdjust();
        assertTrue(controller.isPaused());
        verify(container).pause();

        // 模拟压力恢复：活跃率回落到 20/50 = 40% <= 50%，排队为 0
        monitor.clearDataSources();
        HikariDataSource recoveredDs0 = createMockHikariDataSource("ds_0", 50, 20, 0);
        monitor.registerDataSource(recoveredDs0);

        assertTrue(monitor.isRecovered());
        assertFalse(monitor.isOverloaded());

        when(container.isPauseRequested()).thenReturn(true);
        controller.checkAndAdjust();

        assertFalse(controller.isPaused());
        verify(container).resume();
    }

    @Test
    @DisplayName("背压错峰保护：处于 paused 状态时微休眠")
    void testAcquirePermissionThrottling() {
        ReflectionTestUtils.setField(controller, "throttleSleepMs", 20L);
        controller.triggerPause();
        assertTrue(controller.isPaused());

        long start = System.currentTimeMillis();
        controller.acquirePermission();
        long cost = System.currentTimeMillis() - start;

        // 应休眠约 20ms
        assertTrue(cost >= 15L);
    }

    /**
     * 监听器 id 配错（或配置中心改掉 listener-id）时必须留下可告警的痕迹：
     * getListenerContainer 返回 null 不能静默 return，否则背压整体失效且日志与指标都看不出来。
     */
    @Test
    @DisplayName("目标监听器不存在时背压留痕而不是静默失效")
    void pauseWithMissingListenerRecordsMiss() {
        when(registry.getListenerContainer(anyString())).thenReturn(null);
        ReflectionTestUtils.setField(controller, "listenerId", "some-renamed-listener");

        controller.triggerPause();

        verify(meterRegistry, atLeastOnce())
                .counter(BackpressureController.METRIC_BACKPRESSURE_MISS_TOTAL,
                        "action", "pause", "cause", "listener_absent");
        verify(container, never()).pause();
    }

}