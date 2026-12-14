package com.ticketflow.redis.config;

import com.ticketflow.redis.stream.MessageConsumer;
import com.ticketflow.redis.stream.RedisStreamConfigProperties;
import com.ticketflow.redis.stream.RedisStreamHandler;
import com.ticketflow.redis.stream.RedisStreamListener;
import com.ticketflow.redis.stream.RedisStreamPushHandler;
import com.ticketflow.redis.constant.RedisStreamConstant;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.ObjectRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.stream.StreamMessageListenerContainer;

import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Redis Stream自动配置。根据配置自动初始化Stream的消费者组、监听容器和相关Bean。
 */
@Slf4j
@EnableConfigurationProperties(RedisStreamConfigProperties.class)
public class RedisStreamAutoConfig {

    @Bean
    public RedisStreamPushHandler redisStreamPushHandler(StringRedisTemplate stringRedisTemplate,
                                                         RedisStreamConfigProperties redisStreamConfigProperties) {
        return new RedisStreamPushHandler(stringRedisTemplate, redisStreamConfigProperties);
    }

    @Bean
    public RedisStreamHandler redisStreamHandler(RedisStreamPushHandler redisStreamPushHandler,
                                                 StringRedisTemplate stringRedisTemplate) {
        return new RedisStreamHandler(redisStreamPushHandler, stringRedisTemplate);
    }

    /**
     * 主要做的是将OrderStreamListener监听绑定消费者，用于接收消息
     *
     * @param redisConnectionFactory redis连接工厂
     * @return StreamMessageListenerContainer
     */
    @Bean
    @ConditionalOnBean(MessageConsumer.class)  // 有消费者才创建容器
    public StreamMessageListenerContainer<String, ObjectRecord<String, String>> streamMessageListenerContainer(

            RedisConnectionFactory redisConnectionFactory,
            RedisStreamConfigProperties redisStreamConfigProperties,
            RedisStreamHandler redisStreamHandler,
            MessageConsumer messageConsumer) {
        // 监听容器选项：轮询5秒、批量10条、专属线程池
        StreamMessageListenerContainer.StreamMessageListenerContainerOptions<String, ObjectRecord<String, String>>
                options = StreamMessageListenerContainer.StreamMessageListenerContainerOptions.builder()
                .pollTimeout(Duration.ofSeconds(5))
                .batchSize(10)
                .targetType(String.class)
                .errorHandler(t -> log.error("出现异常", t))
                .executor(createThreadPool()).build();  // 核心=CPU核数，拒绝策略CallerRuns
        StreamMessageListenerContainer<String, ObjectRecord<String, String>> container =
                StreamMessageListenerContainer.create(redisConnectionFactory, options);
        checkConsumerType(redisStreamConfigProperties.getConsumerType());
        RedisStreamListener redisStreamListener = new RedisStreamListener(messageConsumer);
        if (RedisStreamConstant.GROUP.equals(redisStreamConfigProperties.getConsumerType())) {
            // group 模式必须显式配置 group + consumerName：缺一个都会在 Consumer.from 里直接炸，
            // 而且报错发生在容器启动阶段，很难和"配置漏了"对上号。这里提前给出可读的失败原因。
            // 另外：本类没有补齐 pending 治理（XPENDING/XCLAIM），消息消费失败会永久滞留在 PEL。
            // 因此 group 模式默认不被支持，除非显式接受这个风险 —— 当前项目一律用 broadcast。
            assertGroupModeConfigured(redisStreamConfigProperties);
            // 消费组模式：先初始化 stream+group，再按"组内未消费"位置接收
            redisStreamHandler.streamBindingGroup(redisStreamConfigProperties.getStreamName(),
                    redisStreamConfigProperties.getConsumerGroup());
            container.receiveAutoAck(Consumer.from(redisStreamConfigProperties.getConsumerGroup(),
                            redisStreamConfigProperties.getConsumerName()),
                    StreamOffset.create(redisStreamConfigProperties.getStreamName(), ReadOffset.lastConsumed()),
                    redisStreamListener);
        } else {
            // 广播模式（本项目用这个）：没有消费组，每个节点各读各的。
            // 必须从 stream 开头读，而不是从 latest 读：
            //   - 从 latest 读 = 本节点启动之前发出的失效通知永远收不到。节目缓存/本地缓存的
            //     失效通知是「删键」语义，节点重启、滚动发布、或短暂断连期间的修改，
            //     在 latest 模式下会一直留在该节点的本地缓存里，直到 TTL 兜底过期。
            //   - 从开头读 = 启动时把 stream 里还留着的消息重放一遍，读完后容器自己记住
            //     lastRecordId 继续按增量读，不会每轮都从头来。
            // 重放是安全的：失效消费者是「删除本地 key」，重放多少次结果都一样（幂等）。
            // 重放量由 RedisStreamPushHandler.STREAM_MAX_LENGTH 封顶（近似裁剪）。
            container.receive(StreamOffset.fromStart(redisStreamConfigProperties.getStreamName()), redisStreamListener);
        }
        container.start();
        return container;
    }

    /**
     * group 模式的启动期校验。
     * <p>
     * 这个分支一直是"从未真实跑通"的代码：{@code consumerName} 从未在 yml 里配置过，
     * 而容器异常时 {@code errorHandler} 只记日志不 ACK —— 消息会留在 PEL 且没有任何 claim 路径。
     * 与其让它在某个环境被误开，不如在这里把前置条件说清楚。
     */
    private void assertGroupModeConfigured(RedisStreamConfigProperties properties) {
        if (properties.getConsumerGroup() == null || properties.getConsumerGroup().isBlank()) {
            throw new TicketFlowFrameException(BaseCode.REDIS_STREAM_CONSUMER_TYPE_NOT_EXIST.getCode(),
                    "consumer-type=group 时必须配置 consumer-group");
        }
        if (properties.getConsumerName() == null || properties.getConsumerName().isBlank()) {
            throw new TicketFlowFrameException(BaseCode.REDIS_STREAM_CONSUMER_TYPE_NOT_EXIST.getCode(),
                    "consumer-type=group 时必须配置 consumer-name（否则 Consumer.from 直接失败）");
        }
        log.warn("Redis Stream 运行在 group 模式：本实现没有 XPENDING/XCLAIM 补偿，"
                + "消费异常的消息会滞留在 PEL 且不会自动重投，确认接受后再启用 stream : {}",
                properties.getStreamName());
    }

    /**
     * Stream 消费线程池：有界队列 + CallerRuns，池满时由提交任务的监听线程自己执行，
     * 宁可拖慢读取也不丢消息。
     */
    public ThreadPoolExecutor createThreadPool() {
        int coreThreadCount = Runtime.getRuntime().availableProcessors();
        AtomicInteger threadCount = new AtomicInteger(1);
        return new ThreadPoolExecutor(
                coreThreadCount,
                2 * coreThreadCount,
                30,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(100),
                r -> {
                    Thread thread = new Thread(r);
                    thread.setName("thread-consumer-stream-task-" + threadCount.getAndIncrement());
                    return thread;
                },
                new ThreadPoolExecutor.CallerRunsPolicy());
    }

    public void checkConsumerType(String consumerType) {
        if ((!RedisStreamConstant.GROUP.equals(consumerType)) && (!RedisStreamConstant.BROADCAST.equals(consumerType))) {
            throw new TicketFlowFrameException(BaseCode.REDIS_STREAM_CONSUMER_TYPE_NOT_EXIST);
        }
    }
}