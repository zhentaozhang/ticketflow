package com.ticketflow.idgenerator.health;

import com.ticketflow.toolkit.WorkAndDataCenterIdHandler;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

/**
 * Snowflake 租约健康检查。
 * <p>
 * 租约连续续约失败达阈值时，本实例仍在用旧 workId 发号，而槽位可能已被新实例抢走 ——
 * 这时的正确动作是"被摘流量"，而不是继续默默发可能重复的 ID。
 * {@code WorkAndDataCenterIdHandler#isLeaseHealthy()} 早就存在，但全仓没有调用方，
 * 所以这个 guard 一直是空的；这里把它接到 actuator 上。
 */
@RequiredArgsConstructor
public class SnowflakeLeaseHealthIndicator implements HealthIndicator {

    private final WorkAndDataCenterIdHandler handler;

    @Override
    public Health health() {
        int slot = handler.getAssignedSlot();
        if (handler.isLeaseHealthy()) {
            return Health.up()
                    .withDetail("slot", slot)
                    .withDetail("workId", slot % 32)
                    .withDetail("dataCenterId", slot / 32)
                    .withDetail("instanceId", handler.getInstanceId())
                    .build();
        }
        return Health.down()
                .withDetail("slot", slot)
                .withDetail("instanceId", handler.getInstanceId())
                .withDetail("reason", "snowflake lease lost or renewing failed repeatedly")
                .build();
    }
}
