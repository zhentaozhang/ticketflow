package com.ticketflow.contract.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 节目种类 vo
 */
@Data
@Schema(description = "节目种类")
public class ProgramCategoryVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 主键id
     */
    @Schema(description = "节目种类id")
    private Long id;

    /**
     * 父id
     */
    @Schema(description = "父种类id")
    private Long parentId;

    /**
     * 名字
     */
    @Schema(description = "种类名字")
    private String name;

    @Schema(description = "1:一级种类 2:二级种类")
    private Integer type;
}
