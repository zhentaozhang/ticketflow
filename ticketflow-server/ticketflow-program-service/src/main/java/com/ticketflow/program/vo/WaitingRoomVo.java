package com.ticketflow.program.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 虚拟排队室结果。
 */
@Data
public class WaitingRoomVo {

    @Schema(description = "节目id")
    private Long programId;

    @Schema(description = "排队序号（0 表示直通放行）")
    private Long seq;

    @Schema(description = "当前放行水位线")
    private Long cursor;

    @Schema(description = "是否已放行")
    private Boolean admitted;

    @Schema(description = "前方等待人数")
    private Long aheadCount;

    @Schema(description = "预计等待秒数（按前方人数估算）")
    private Long estimatedSeconds;

    @Schema(description = "无状态准入通行证（已放行/直通时返回，下单时随 X-Admission-Pass 携带）")
    private String admissionPass;
}
