package com.ticketflow.redisson.delayqueue;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 延迟队列发送入口。
 *
 * sendMessage(topic, content, delayTime, unit) 是发送延迟消息的统一入口。
 *
 * 内部按 topic 缓存 DelayQueueProduceCombine（ConcurrentHashMap），
 * 首次调用 computeIfAbsent 时创建 topic 对应的全部分区队列。
 */
public class DelayQueueContext {
    
    private final DelayQueueBasePart delayQueueBasePart;
    /**
     * key为topic主题，value为发送消息的处理器
     */
    private final Map<String, DelayQueueProduceCombine> delayQueueProduceCombineMap = new ConcurrentHashMap<>();
    
    public DelayQueueContext(DelayQueueBasePart delayQueueBasePart){
        this.delayQueueBasePart = delayQueueBasePart;
    }
    
    /**
     * 发送延迟消息：按 topic 懒加载分区队列并写入其中一个分区。
     *
     * @param topic     主题名
     * @param content   消息内容
     * @param delayTime 延迟时间
     * @param timeUnit  时间单位
     */
    public void sendMessage(String topic,String content,long delayTime, TimeUnit timeUnit) {
        DelayQueueProduceCombine delayQueueProduceCombine = delayQueueProduceCombineMap.computeIfAbsent(
                topic, k -> new DelayQueueProduceCombine(delayQueueBasePart,topic));
        delayQueueProduceCombine.offer(content,delayTime,timeUnit);
    }
}
