package com.ticketflow.service.enums;

/**
 * 基础状态枚举。通用的运行状态。
 * 取值: RUN(1=正常)
 * <p>
 * 仅 base-data-service 消费（渠道数据表的 status 列）。
 */
public enum Status {

    RUN(1);

    private final Integer code;

    Status(Integer code) {
        this.code = code;
    }

    public Integer getCode() {
        return code;
    }
}
