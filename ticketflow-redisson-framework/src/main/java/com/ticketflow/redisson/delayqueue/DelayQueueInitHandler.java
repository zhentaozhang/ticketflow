package com.ticketflow.redisson.delayqueue;

import cn.hutool.core.collection.CollectionUtil;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.SmartLifecycle;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 延迟队列初始化——监听 ApplicationStartedEvent，在 Spring 容器就绪后启动所有 topic 的消费者。
 *
 * 从 Spring 容器中获取所有 ConsumerTask Bean，
 * 为每个 topic 创建 DelayConsumerQueue，启动独立线程池消费到期消息。
 * 实现 SmartLifecycle（最高 phase），确保应用停机时在 RedissonClient 等底层基础设施销毁前优先停止消费者监听线程。
 */
public class DelayQueueInitHandler implements ApplicationListener<ApplicationStartedEvent>, SmartLifecycle {
    
    private final DelayQueueBasePart delayQueueBasePart;
    
    private final List<DelayConsumerQueue> delayConsumerQueueList = new ArrayList<>();

    private final AtomicBoolean running = new AtomicBoolean(false);
    
    public DelayQueueInitHandler(DelayQueueBasePart delayQueueBasePart){
        this.delayQueueBasePart = delayQueueBasePart;
    }
    
    /**
     * 容器启动完成后，为每个 {@code ConsumerTask} 按隔离区数量创建并启动延迟队列消费者。
     */
    @Override
    public void onApplicationEvent(ApplicationStartedEvent event) {

        Map<String, ConsumerTask> consumerTaskMap = event.getApplicationContext().getBeansOfType(ConsumerTask.class);
        if (CollectionUtil.isEmpty(consumerTaskMap)) {
            return;
        }
        Integer isolationRegionCount = delayQueueBasePart.getDelayQueueProperties().getIsolationRegionCount();
        // 每个 topic 按隔离区数量建 N 个消费者队列（topic-i），分区数与命名必须和生产端
        // DelayQueueProduceCombine 完全一致；少建一个分区，落到该分区的消息就永远没人消费。
        for (ConsumerTask consumerTask : consumerTaskMap.values()) {
            for(int i = 0; i < isolationRegionCount; i++) {
                DelayConsumerQueue delayConsumerQueue = new DelayConsumerQueue(delayQueueBasePart, consumerTask,
                        consumerTask.topic() + "-" + i);
                delayConsumerQueueList.add(delayConsumerQueue);
                delayConsumerQueue.listenStart();
            }
        }
        running.set(true);
    }

    /**
     * 停机：关闭所有消费者队列（先停监听再回投未执行消息）。
     */
    @PreDestroy
    public void shutdown() {
        if (running.compareAndSet(true, false) || !delayConsumerQueueList.isEmpty()) {
            delayConsumerQueueList.forEach(DelayConsumerQueue::shutdown);
        }
    }

    /**
     * SmartLifecycle 空实现：实际启动由 {@link #onApplicationEvent} 驱动。
     */
    @Override
    public void start() {
        // 由 ApplicationStartedEvent 驱动启动
    }

    /**
     * SmartLifecycle 停止回调，等价于 {@link #shutdown()}。
     */
    @Override
    public void stop() {
        shutdown();
    }

    /**
     * 是否已启动消费者。
     */
    @Override
    public boolean isRunning() {
        return running.get();
    }

    /**
     * 最高 phase：保证在 RedissonClient 等基础设施销毁前先停止消费者监听。
     */
    @Override
    public int getPhase() {
        return Integer.MAX_VALUE;
    }
}
