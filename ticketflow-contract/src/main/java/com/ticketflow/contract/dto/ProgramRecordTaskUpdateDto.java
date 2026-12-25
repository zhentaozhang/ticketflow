package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.Set;

/**
 * 节目对账记录任务 dto
 */
@Data
@Schema(description = "节目对账记录修改任务")
public class ProgramRecordTaskUpdateDto {
    
    @Schema(description = "对账记录主键id集合")
    @NotNull
    private Set<Long> idSet;
    
    @Schema(description = "修改之前的处理状态 1:未处理 1:已处理")
    @NotNull
    private Integer beforeHandleStatus;
    
    @Schema(description = "修改之后的处理状态 1:未处理 1:已处理")
    @NotNull
    private Integer afterHandleStatus;
}