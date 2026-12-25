package com.ticketflow.contract.domain;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Lua 座位-购票人映射，ID 以字符串传输。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class LuaSeatUser {

    private String seatId;
    private String ticketUserId;
}
