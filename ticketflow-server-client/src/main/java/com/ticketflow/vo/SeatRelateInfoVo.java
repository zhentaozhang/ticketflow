package com.ticketflow.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.util.Date;
import java.util.List;
import java.util.Map;

/**
 * 座位相关信息 vo
 */
@Data
@Schema(description = "座位相关信息")
public class SeatRelateInfoVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "节目表id")
    private Long programId;
    
    @Schema(description = "地点")
    private String place;
    
    @Schema(description = "演出时间")
    private Date showTime;
    
    @Schema(description = "演出时间所在的星期")
    private String showWeekTime;
    
    @Schema(description = "价格集合")
    private List<String> priceList;
    
    @Schema(description = "座位集合")
    private Map<String,List<SeatVo>> seatVoMap;
   
}