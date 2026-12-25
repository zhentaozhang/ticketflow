package com.ticketflow.user.service.enums;

/**
 * 基础状态枚举。通用的运行状态。
 * 取值: RUN(1=正常)
 * <p>
 * 仅渠道数据表的 status 列使用。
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
