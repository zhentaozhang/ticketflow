package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 节目搜索 dto
 */
@Data
@EqualsAndHashCode(callSuper = true)
@Schema(description = "节目搜索")
public class ProgramSearchDto extends ProgramPageListDto {

    @Schema(description = "搜索内容")
    private String content;
}
