package com.ticketflow.contract.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 账户下订单数量 vo
 */
@Data
@Schema(description = "账户下订单数量")
public class AccountOrderCountVo {
    
    @Schema(description = "账户下的订单数量")
    private Integer count;
}
