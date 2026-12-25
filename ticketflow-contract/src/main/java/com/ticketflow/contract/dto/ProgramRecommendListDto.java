package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 节目推荐列表查询 dto
 */
@Data
@Schema(description = "节目推荐列表")
public class ProgramRecommendListDto {
    
    @Schema(description = "所在区域id")
    private Long areaId;
    
    @Schema(description = "父节目类型id")
    private Long parentProgramCategoryId;
    
    @Schema(description = "查看节目详情时，调用推荐列表时要传入此节目id")
    private Long programId;
}
