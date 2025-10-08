package com.ticketflow.enums;

/**
 * 节目订单版本。定义下单接口版本(v1/v2)，
 * 用于灰度发布和接口升级兼容。
 * 取值: V1/V2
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