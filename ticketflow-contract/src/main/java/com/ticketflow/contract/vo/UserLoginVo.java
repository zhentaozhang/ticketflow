package com.ticketflow.contract.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 用户登录 vo
 */
@Data
@Schema(description = "用户登录返回实体")
public class UserLoginVo {
    
    @Schema(description = "用户id")
    private Long userId;
    
    @Schema(description = "token")
    private String token;
}
