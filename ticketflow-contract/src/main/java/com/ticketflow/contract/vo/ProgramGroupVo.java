package com.ticketflow.contract.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.util.Date;
import java.util.List;

/**
 * 节目分组 vo
 */
@Data
@Schema(description = "节目分组")
public class ProgramGroupVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;
    
    @Schema(description = "主键id")
    private Long id;
    
    @Schema(description = "节目简单信息集合")
    private List<ProgramSimpleInfoVo> programSimpleInfoVoList;
    
    @Schema(description = "最近的节目演出时间")
    private Date recentShowTime;
}
