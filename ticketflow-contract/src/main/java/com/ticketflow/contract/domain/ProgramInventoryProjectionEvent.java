package com.ticketflow.contract.domain;

import com.ticketflow.contract.dto.TicketCategoryCountDto;
import lombok.Data;

import java.util.List;

/**
 * 节目库存投影事件（订单服务 → 节目服务 Kafka）。
 * <p>
 * 目标锁座状态取值：11=LOCKED、12=RELEASED、13=SOLD；
 * 操作状态取值与 OrderStatus 对齐：1=CREATE、2=CANCEL、3=PAY、4=REFUND。
 */
@Data
public class ProgramInventoryProjectionEvent {

    public static final int LOCK_STATUS_LOCKED = 11;
    public static final int LOCK_STATUS_RELEASED = 12;
    public static final int LOCK_STATUS_SOLD = 13;

    public static final int OPERATE_CREATE = 1;
    public static final int OPERATE_CANCEL = 2;
    public static final int OPERATE_PAY = 3;
    public static final int OPERATE_REFUND = 4;

    private Long orderNumber;

    private Long programId;

    private Integer targetLockStatus;

    private Integer operateOrderStatus;

    private List<Long> seatIds;

    private List<TicketCategoryCountDto> categoryCounts;

    private Long eventTimeMs;
}
