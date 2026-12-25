package com.ticketflow.contract.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.util.Date;

/**
 * 节目对账记录任务 vo
 */
@Data
@Schema(description = "节目对账记录任务")
public class ProgramRecordTaskVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 主键id
     */
    @Schema(description = "区域id")
    private Long id;

    @Schema(description = "节目表id")
    private Long programId;

    @Schema(description = "处理状态 1:未处理 1:已处理")
    private Integer handleStatus;

    @Schema(description = "创建时间")
    private Date createTime;
}
