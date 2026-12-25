package com.ticketflow.contract.domain;

import lombok.Data;

import java.math.BigDecimal;

/**
 * Lua 下单载荷：座位快照，所有 ID 以字符串传输。
 */
@Data
public class LuaSeat {

    private String id;
    private String programId;
    private String ticketCategoryId;
    private String ticketUserId;
    private Integer rowCode;
    private Integer colCode;
    private Integer seatType;
    private String seatTypeName;
    private BigDecimal price;
    private Integer sellStatus;
    private Integer denseIdx;
    private BigDecimal expectedPrice;
}
