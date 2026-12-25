package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 用户密码更新 dto
 */
@Data
@Schema(description = "修改用户密码")
public class UserUpdatePasswordDto implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;
    
    @Schema(description = "用户id（由网关按登录态注入，请求体中的值会被忽略）")
    private Long id;
    
    @Schema(description = "原密码（校验操作人身份）")
    @NotBlank
    private String oldPassword;

    @Schema(description = "新密码")
    @NotBlank
    private String password;
    
}