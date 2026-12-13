package com.ticketflow.enums;

/**
 * 节目订单版本：下单接口的版本标识。
 * <p>
 * <b>当前只有 V2 在跑</b>。V1 是"同步锁座"的历史链路，其 {@code ProgramOrderStrategy} 实现
 * 已经不存在（{@code strategy/impl} 下只有 V2），因此没有任何路径能创建出 V1 订单；
 * 节目服务的 {@code operateProgramData} 也对非 V2 直接拒绝。
 * <p>
 * V1 常量保留是因为 {@code d_order.order_version} 是落库字段，历史行里可能有 1，
 * 读到它时需要一个可读的枚举值来说明"这是什么"，而不是一个裸数字。
 * 新增版本时：加常量 + 加对应 {@code ProgramOrderStrategy} 实现即可，
 * {@code ProgramOrderContext} 会按 {@code version()} 自动注册。
 */
public enum ProgramOrderVersion {
    /**
     * V1：同步 RPC 基线版本
     */
    V1_VERSION("v1", 1),

    /**
     * V2：异步削峰生产级版本
     */
    V2_VERSION("v2", 2),
    ;

    private final String version;

    private final Integer value;

    ProgramOrderVersion(String version, Integer value) {
        this.version = version;
        this.value = value;
    }

    public String getVersion() {
        return version;
    }

    public Integer getValue() {
        return value;
    }
}