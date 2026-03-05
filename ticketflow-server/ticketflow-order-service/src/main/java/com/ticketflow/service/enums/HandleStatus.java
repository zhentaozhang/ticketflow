package com.ticketflow.service.enums;

/**
 * 处理状态枚举。通用的未处理/已处理二元状态。
 * 取值: NO_HANDLE(未处理), YES_HANDLE(已处理)
 * <p>
 * 仅 order-service 消费（对账任务与订单任务表的 handle_status 列），
 * 原先放在 common 会让所有服务一起背上这张表。
 */
public enum HandleStatus {

    NO_HANDLE(1),
    YES_HANDLE(2);

    private final Integer code;

    HandleStatus(Integer code) {
        this.code = code;
    }

    public Integer getCode() {
        return code;
    }
}
