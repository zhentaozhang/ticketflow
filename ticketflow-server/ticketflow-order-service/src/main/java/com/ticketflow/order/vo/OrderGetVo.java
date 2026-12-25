package com.ticketflow.order.vo;

import com.ticketflow.contract.vo.OrderTicketInfoVo;
import com.ticketflow.contract.vo.UserAndTicketUserInfoVo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;
import java.util.Date;
import java.util.List;

/**
 * 订单详情 vo
 */
@Data
@Schema(description = "订单详情")
public class OrderGetVo {
    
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
    
    @Schema(description = "节目是否允许选座 1:允许选座 0:不允许选座")
    private Integer programPermitChooseSeat;
    
    @Schema(description = "配送方式")
    private String distributionMode;
    
    @Schema(description = "取票方式")
    private String takeTicketMode;

    @Schema(description = "订单价格")
    private BigDecimal orderPrice;
    
    @Schema(description = "支付订单方式")
    private Integer payOrderType;
    
    @Schema(description = "订单状态 1:未支付 2:已取消 3:已支付 4:已退单")
    private Integer orderStatus;
    
    @Schema(description = "生成订单时间")
    private Date createOrderTime;
    
    @Schema(description = "取消订单时间")
    private Date cancelOrderTime;
    
    @Schema(description = "支付订单时间")
    private Date payOrderTime;
    
    @Schema(description = "购票订单集合")
    private List<OrderTicketInfoVo> orderTicketInfoVoList;
    
    @Schema(description = "用户和购票人信息")
    private UserAndTicketUserInfoVo userAndTicketUserInfoVo;
}
