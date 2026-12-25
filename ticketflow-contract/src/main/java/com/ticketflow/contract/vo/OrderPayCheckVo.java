package com.ticketflow.contract.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;
import java.util.Date;

/**
 * 订单支付后状态检查 vo
 */
@Data
@Schema(description = "订单支付后状态检查")
public class OrderPayCheckVo {
    
    @Schema(description = "订单id")
    private Long id;
    
    @Schema(description = "节目表id")
    private Long programId;

    @Schema(description = "用户id")
    private Long userId;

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

    @Schema(description = "退款订单时间")
    private Date refundOrderTime;
}
