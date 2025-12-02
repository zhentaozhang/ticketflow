package com.ticketflow.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 用户更新 dto
 */
@Data
@Schema(description = "修改用户")
public class UserUpdateDto implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;
    
    @Schema(description = "用户id（由网关按登录态注入，请求体中的值会被忽略）")
    private Long id;
    
    @Schema(description = "用户名字")
    private String name;

    @Schema(description = "用户真实名字")
    private String relName;
    
    @Schema(description = "性别 1:男 2:女")
    private Integer gender;
    
    @Schema(description = "手机号")
    private String mobile;
    
    @Schema(description = "身份证号码")
    private String idNumber;
    
}
