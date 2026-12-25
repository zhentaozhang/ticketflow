package com.ticketflow.program.vo;

import com.ticketflow.contract.vo.ProgramListVo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;

/**
 * 主页节目列表 Vo
 */
@Data
@Schema(description = "节目主页列表")
public class ProgramHomeVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "类型名字")
    private String categoryName;

    @Schema(description = "类型id")
    private Long categoryId;

    @Schema(description = "节目列表")
    private List<ProgramListVo> programListVoList;
}
