package com.ticketflow.order.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 候补取消请求。
 */
@Data
public class WaitlistCancelDto {

    @Schema(description = "候补号")
    private Long waitlistNo;
}
