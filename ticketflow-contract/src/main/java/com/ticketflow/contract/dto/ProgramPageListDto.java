package com.ticketflow.contract.dto;

import com.ticketflow.page.BasePageDto;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.Date;

/**
 * 节目分页查询 dto
 */
@Data
@EqualsAndHashCode(callSuper = true)
@Schema(description = "节目分页")
public class ProgramPageListDto extends BasePageDto {

    @Schema(description = "所在区域id")
    private Long areaId;

    @Schema(description = "父节目类型id")
    private Long parentProgramCategoryId;

    @Schema(description = "节目类型id")
    private Long programCategoryId;

    @Schema(description = "0:全部 1:今天 2:明天 3:一周内 4:一个月内 5:按日历")
    @NotNull
    private Integer timeType;

    @Schema(description = "开始时间(如果timeType = 5，此项必填)")
    private Date startDateTime;

    @Schema(description = "结束时间(如果timeType = 5，此项必填)")
    private Date endDateTime;

    @Schema(description = "查询方式 1:相关度排序(默认) 2:推荐排序 3:最近开场 4:最新上架")
    private Integer type = 1;
}