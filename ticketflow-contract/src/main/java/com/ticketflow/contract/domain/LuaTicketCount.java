package com.ticketflow.contract.domain;

import lombok.Data;

/**
 * Lua 下单载荷：票档数量与预拼好的 Hash key。
 * <p>
 * ID 必须是字符串，避免 cjson 将超过 2^53 的 long 解析成 double。
 */
@Data
public class LuaTicketCount {

    private String programTicketRemainNumberHashKey;
    private String seatLockHashKey;
    private String ticketCategoryId;
    private Long ticketCount;
}
