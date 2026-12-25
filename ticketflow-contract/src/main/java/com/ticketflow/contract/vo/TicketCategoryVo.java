package com.ticketflow.contract.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;

/**
 * 票档信息VO。节目的票价分类详情，包括票档名称、价格和余量。
 */
@Data
@Schema(description = "票档")
public class TicketCategoryVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "主键id")
    private Long id;

    @Schema(description = "介绍")
    private String introduce;

    @Schema(description = "价格")
    private BigDecimal price;
}
