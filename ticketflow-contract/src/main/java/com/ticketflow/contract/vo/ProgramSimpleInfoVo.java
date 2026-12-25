package com.ticketflow.contract.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 节目简单信息 vo
 */
@Data
@Schema(description = "节目简单信息")
public class ProgramSimpleInfoVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;
    
    @Schema(description = "主键id")
    private Long programId;
    
    @Schema(description = "地区id")
    private Long areaId;
    
    @Schema(description = "地区名字")
    private String areaIdName;
}

