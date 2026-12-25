package com.ticketflow.order.messaging.backpressure;

import com.ticketflow.observability.BusinessMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 订单消费端自适应背压控制器。
 * <p>
 * 联动 {@link DataSourcePoolMonitor} 实时评估底层分片数据库连接池状态：
 * 1. 发现连接池排队过载时，原子触发 {@code pause()} 暂停 Kafka 消息拉取，并记 Prometheus 埋点；
 * 2. 数据库平稳恢复后，自动触发 {@code resume()} 恢复消费；
 * 3. 并发消费在执行事务写库前调用 {@code acquirePermission()}，处于背压高位时微错峰，杜绝 48 个线程并行打穿 DB。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderConsumerBackpressureController {

    public static final String DEFAULT_LISTENER_ID = "createOrderKafkaListener";
    public static final String METRIC_BACKPRESSURE_PAUSE_TOTAL = "order_consumer_backpressure_pause_total";
    public static final String METRIC_BACKPRESSURE_RESUME_TOTAL = "order_consumer_backpressure_resume_total";

    /**
     * 暂停/恢复的目标容器不存在时的计数。
     * <p>
     * 监听器 id 配错（或配置中心改掉 spring.kafka.consumer.listener-id）时，
     * getListenerContainer 返回 null，pause 变成静默 no-op —— 背压整体失效但日志里看不出来。
     * 这个指标非零就说明「背压开关在，但按不到刹车上」。
     */
    public static final String METRIC_BACKPRESSURE_MISS_TOTAL = "order_consumer_backpressure_miss_total";

    /**
     * 背压总开关。调度线程每 500ms 读一次，配置中心改了要立刻生效，所以是 volatile；
     * 没有对外 setter：开关只在启动时由配置注入，运行期改配置靠 Spring 的 @Value 刷新。
     */
    @Value("${ticketflow.backpressure.enabled:true}")
    private volatile boolean enabled = true;

    /**
     * 背压期间每个消费线程的错峰休眠时长。同上，调度线程与消费线程都会读，故 volatile。
     */
    @Value("${ticketflow.backpressure.throttle-sleep-ms:50}")
    private volatile long throttleSleepMs = 50L;

    /**
     * 目标监听器 id，必须与 @KafkaListener#id 的取值一致。
     * <p>
     * 不能硬编码：一旦监听器 id 被配置中心改掉（spring.kafka.consumer.listener-id），
     * 这里就拿不到容器，pause/resume 全部静默失效。
     */
    @Value("${spring.kafka.consumer.listener-id:" + "createOrderKafkaListener" + "}")
    private String listenerId = DEFAULT_LISTENER_ID;

    private final AtomicBoolean paused = new AtomicBoolean(false);

    private final DataSourcePoolMonitor dataSourcePoolMonitor;
    @Autowired(required = false)
    private KafkaListenerEndpointRegistry kafkaListenerEndpointRegistry;

    @Autowired(required = false)
    private MeterRegistry meterRegistry;

    /**
     * 周期性自适应背压巡检（默认 500ms 一次，反应迅速同时无锁轻量）
     */
    @Scheduled(fixedDelayString = "${ticketflow.backpressure.check-interval-ms:500}")
    public void scheduleBackpressureCheck() {
        if (!enabled) {
            return;
        }
        checkAndAdjust();
    }

    /**
     * 检测并调整背压状态
     */
    public synchronized void checkAndAdjust() {
        if (!enabled) {
            return;
        }

        if (dataSourcePoolMonitor.isOverloaded()) {
            triggerPause();
        } else if (paused.get() && dataSourcePoolMonitor.isRecovered()) {
            triggerResume();
        }
    }

    /**
     * 触发暂停拉取新消息
     */
    public void triggerPause() {
        if (paused.compareAndSet(false, true)) {
            log.warn("[BACKPRESSURE_TRIGGERED] 数据库连接池排队超限，订单消费端实施背压暂停拉取！连接池快照: {}",
                    dataSourcePoolMonitor.getPoolSummary());
            pauseListenerContainer();
            if (meterRegistry != null) {
                BusinessMetrics.increment(meterRegistry, METRIC_BACKPRESSURE_PAUSE_TOTAL);
            }
        }
    }

    /**
     * 触发恢复拉取
     */
    public void triggerResume() {
        if (paused.compareAndSet(true, false)) {
            log.info("[BACKPRESSURE_RELEASED] 数据库连接池压力缓解平稳，订单消费端恢复消息拉取。连接池快照: {}",
                    dataSourcePoolMonitor.getPoolSummary());
            resumeListenerContainer();
            if (meterRegistry != null) {
                BusinessMetrics.increment(meterRegistry, METRIC_BACKPRESSURE_RESUME_TOTAL);
            }
        }
    }

    /**
     * 消费线程进入落库事务前的背压防线：若当前正处于背压高位，微休眠错峰执行
     */
    public void acquirePermission() {
        if (!enabled || !paused.get()) {
            return;
        }
        try {
            log.debug("[BACKPRESSURE_THROTTLE] 消费线程遇背压高位，微错峰 {} ms", throttleSleepMs);
            Thread.sleep(throttleSleepMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public boolean isPaused() {
        return paused.get();
    }

    private void pauseListenerContainer() {
        MessageListenerContainer container = resolveContainer("pause");
        if (container != null && !container.isPauseRequested()) {
            container.pause();
            log.info("Kafka 监听器容器 [{}] 已暂停拉取", listenerId);
        }
    }

    private void resumeListenerContainer() {
        MessageListenerContainer container = resolveContainer("resume");
        if (container != null && container.isPauseRequested()) {
            container.resume();
            log.info("Kafka 监听器容器 [{}] 已恢复拉取", listenerId);
        }
    }

    /**
     * 取目标容器；取不到时明确告警并打点，而不是静默 return。
     */
    private MessageListenerContainer resolveContainer(String action) {
        if (kafkaListenerEndpointRegistry == null) {
            recordMiss(action, "registry_absent");
            return null;
        }
        MessageListenerContainer container = kafkaListenerEndpointRegistry.getListenerContainer(listenerId);
        if (container == null) {
            recordMiss(action, "listener_absent");
            log.error("[BACKPRESSURE_MISS] 监听器容器 [{}] 不存在，{} 未生效，检查 spring.kafka.consumer.listener-id",
                    listenerId, action);
        }
        return container;
    }

    private void recordMiss(String action, String cause) {
        if (meterRegistry != null) {
            BusinessMetrics.increment(meterRegistry, METRIC_BACKPRESSURE_MISS_TOTAL,
                    "action", action, "cause", cause);
        }
    }

    String getListenerId() {
        return listenerId;
    }
}