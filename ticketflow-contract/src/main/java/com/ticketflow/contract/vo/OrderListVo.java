package com.ticketflow.contract.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;
import java.util.Date;

/**
 * 订单列表 vo
 */
@Data
@Schema(description = "订单列表")
public class OrderListVo {
    
    @Schema(description = "订单编号")
    private Long orderNumber;
    
    @Schema(description = "节目表id")
    private Long programId;
    
    @Schema(description = "节目图片介绍")
    private String programItemPicture;

    @Schema(description = "用户id")
    private Long userId;
    
    @Schema(description = "节目标题")
    private String programTitle;
    
    @Schema(description = "节目地点")
    private String programPlace;
    
    @Schema(description = "节目演出时间")
    private Date programShowTime;

    @Schema(description = "订单价格")
    private BigDecimal orderPrice;
    
    @Schema(description = "支付订单方式")
    private Integer payOrderType;
    
    @Schema(description = "订单状态 1:未支付 2:已取消 3:已支付 4:已退单")
    private Integer orderStatus;
    
    @Schema(description = "生成订单时间")
    private Date createOrderTime;
    
    @Schema(description = "票品张数")
    private Integer ticketCount;
}
