package com.ticketflow.redisson.event;

import cn.hutool.core.collection.CollectionUtil;
import com.ticketflow.redisson.context.DelayQueueBasePart;
import com.ticketflow.redisson.core.ConsumerTask;
import com.ticketflow.redisson.core.DelayConsumerQueue;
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

    @PreDestroy
    public void shutdown() {
        if (running.compareAndSet(true, false) || !delayConsumerQueueList.isEmpty()) {
            delayConsumerQueueList.forEach(DelayConsumerQueue::shutdown);
        }
    }

    @Override
    public void start() {
        // 由 ApplicationStartedEvent 驱动启动
    }

    @Override
    public void stop() {
        shutdown();
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public int getPhase() {
        return Integer.MAX_VALUE;
    }
}
