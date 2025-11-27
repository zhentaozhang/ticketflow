package com.ticketflow.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.Date;

/**
 * 节目对账记录任务 dto
 */
@Data
@Schema(description = "节目对账记录查询任务")
public class ProgramRecordTaskListDto {
    
    @Schema(description = "创建时间")
    @NotNull
    private Date createTime;
    
    @Schema(description = "处理状态 1:未处理 1:已处理")
    @NotNull
    private Integer handleStatus;
}