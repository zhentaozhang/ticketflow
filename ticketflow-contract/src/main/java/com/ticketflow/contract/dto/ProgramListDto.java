package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * 主页节目列表查询 dto
 */
@Data
@Schema(description = "主页节目列表")
public class ProgramListDto {

    @Schema(description = "所在区域id")
    private Long areaId;

    @Schema(description = "父节目类型id集合")
    @NotNull
    @Size(max = 4)
    private List<Long> parentProgramCategoryIds;
}