package com.ticketflow.enums;

/**
 * 节目订单版本：下单接口的版本标识。
 * <p>
 * <b>当前只允许 V2</b>：没有任何路径能创建出 V1 订单，节目服务的
 * {@code operateProgramData} 也对非 V2 直接拒绝。
 * <p>
 * V1 常量保留是因为 {@code d_order.order_version} 是落库字段，存量行可能为 1，
 * 读到它时需要可读的枚举值而不是裸数字。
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