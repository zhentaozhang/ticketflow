package com.ticketflow.idgenerator.config;

import com.ticketflow.idgenerator.health.SnowflakeLeaseHealthIndicator;
import com.ticketflow.idgenerator.SnowflakeIdGenerator;
import com.ticketflow.idgenerator.WorkAndDataCenterIdHandler;
import com.ticketflow.idgenerator.WorkDataCenterId;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 分布式ID自动配置。初始化雪花算法ID生成器及相关Bean。
 */
public class IdGeneratorAutoConfig {

    @Bean
    public WorkAndDataCenterIdHandler workAndDataCenterIdHandler(StringRedisTemplate stringRedisTemplate) {
        return new WorkAndDataCenterIdHandler(stringRedisTemplate);
    }

    @Bean
    public WorkDataCenterId workDataCenterId(WorkAndDataCenterIdHandler workAndDataCenterIdHandler) {
        return workAndDataCenterIdHandler.getWorkAndDataCenterId();
    }

    @Bean
    public SnowflakeIdGenerator snowflakeIdGenerator(WorkDataCenterId workDataCenterId) {
        return new SnowflakeIdGenerator(workDataCenterId);
    }

    /**
     * 租约健康检查：租约丢失时把实例标成 DOWN，由 readiness 摘流量。
     * 没有 actuator 的上下文（工具、单测）不注册。
     */
    @Bean
    @ConditionalOnClass(HealthIndicator.class)
    public SnowflakeLeaseHealthIndicator snowflakeLeaseHealthIndicator(WorkAndDataCenterIdHandler handler) {
        return new SnowflakeLeaseHealthIndicator(handler);
    }
}