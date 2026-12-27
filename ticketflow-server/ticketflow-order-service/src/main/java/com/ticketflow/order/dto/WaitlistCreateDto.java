package com.ticketflow.order.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * 候补创建请求。
 */
@Data
public class WaitlistCreateDto {

    @Schema(description = "节目id")
    private Long programId;

    @Schema(description = "票档id")
    private Long ticketCategoryId;

    @Schema(description = "候补票数（默认 1，上限 ticketflow.waitlist.max-ticket-count）")
    private Integer ticketCount;

    @Schema(description = "是否要求连座")
    private Boolean requireContiguous;

    @Schema(description = "观演人id列表（非空时数量须等于 ticketCount）")
    private List<Long> ticketUserIds;

    @Schema(description = "期望总价（非空时须与票档价格一致，否则 PRICE_ERROR）")
    private BigDecimal totalAmount;

    @Schema(description = "候补有效期（分钟，默认 30，上限 ticketflow.waitlist.max-expire-minutes）")
    private Long expireMinutes;
}
