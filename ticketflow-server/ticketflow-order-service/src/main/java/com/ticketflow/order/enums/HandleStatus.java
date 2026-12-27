package com.ticketflow.order.enums;

/**
 * 处理状态枚举。通用的未处理/已处理二元状态。
 * 取值: NO_HANDLE(未处理), YES_HANDLE(已处理)
 * <p>
 * 仅 order-service 消费（对账任务与订单任务表的 handle_status 列），
 * 因此留在本模块而非 common，避免其他服务依赖该枚举。
 */
public enum HandleStatus {

    /** 未处理：对账任务待扫描。 */
    NO_HANDLE(1),
    /** 已处理：对账任务已消费该记录。 */
    YES_HANDLE(2);

    private final Integer code;

    HandleStatus(Integer code) {
        this.code = code;
    }

    public Integer getCode() {
        return code;
    }
}
