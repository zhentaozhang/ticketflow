package com.ticketflow.contract.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.util.Date;

/**
 * 节目列表 vo
 */
@Data
@Schema(description = "节目列表")
public class ProgramListVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;
    
    @Schema(description = "主键id")
    private Long id;
    
    @Schema(description = "标题")
    private String title;
    
    @Schema(description = "艺人")
    private String actor;
    
    @Schema(description = "地点")
    private String place;
    
    @Schema(description = "图片介绍")
    private String itemPicture;
    
    @Schema(description = "区域id")
    private Long areaId;

    @Schema(description = "区域名字")
    private String areaName;
    
    @Schema(description = "节目类型表id")
    private Long programCategoryId;
    
    @Schema(description = "节目类型表名字")
    private String programCategoryName;
    
    @Schema(description = "父节目类型表id")
    private Long parentProgramCategoryId;
    
    @Schema(description = "父节目类型表名字")
    private String parentProgramCategoryName;
    
    @Schema(description = "演出时间")
    private Date showTime;
    
    @Schema(description = "演出时间(精确到天)")
    private Date showDayTime;
    
    @Schema(description = "演出时间所在的星期")
    private String showWeekTime;
    
    @Schema(description = "最低价格")
    private BigDecimal minPrice;
    
    @Schema(description = "最高价格")
    private BigDecimal maxPrice;
}
