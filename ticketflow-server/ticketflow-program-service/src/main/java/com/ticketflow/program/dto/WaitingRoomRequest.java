package com.ticketflow.program.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 虚拟排队室请求参数。
 */
@Data
public class WaitingRoomRequest {

    @Schema(description = "节目id")
    private Long programId;
}
