package com.ticketflow.contract.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 地区VO。行政区域信息，包括省、市、区三级。
 */
@Data
@Schema(description = "区域数据")
public class AreaVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "区域id")
    private Long id;

    @Schema(description = "父区域id")
    private Long parentId;
    @Schema(description = "区域名字")
    private String name;

    @Schema(description = "1:省 2:区 3:县")
    private Integer type;

    @Schema(description = "1:是 0:否")
    private Integer municipality;
}
