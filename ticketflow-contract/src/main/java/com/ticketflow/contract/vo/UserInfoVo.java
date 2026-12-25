package com.ticketflow.contract.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 用户订单信息VO。订单关联的用户和购票人信息展示。
 */

@Data
@Schema(description = "用户数据")
public class UserInfoVo {
    
    @Schema(description = "用户id")
    private Long id;
    
    @Schema(description = "用户名字")
    private String name;
    
    @Schema(description = "用户真实名字")
    private String relName;
    
    @Schema(description = "1:男 2:女")
    private Integer gender;
    
    @Schema(description = "用户手机号")
    private String mobile;
    
    @Schema(description = "收货地址")
    private String address;
}
