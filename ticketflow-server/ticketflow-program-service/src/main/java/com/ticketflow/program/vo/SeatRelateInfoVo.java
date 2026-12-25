package com.ticketflow.program.vo;

import com.ticketflow.contract.vo.SeatVo;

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

    /**
     * 座位图版本。座位状态每变一次（锁座/支付/取消/退款）就自增，
     * 客户端把它当 ETag 回传，版本没变时服务端返回 304、不带座位体。
     */
    @Schema(description = "座位图版本（ETag）")
    private String seatVersion;

    /**
     * 座位图未变更标记。
     * <p>
     * 刻意不用 HTTP 304：这里是带 body 的 POST，浏览器不会替我们做条件请求缓存，
     * 而前端 HTTP 客户端把 304 当非 2xx 处理，会走进错误分支。
     * 用一个显式字段表达「版本没变、沿用你手里那份」，语义更清楚也不会踩客户端的坑。
     */
    @Schema(description = "座位图未变更，客户端应沿用本地数据")
    private Boolean notModified;
   
}
