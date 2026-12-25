package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 用户邮箱更新 dto
 */
@Data
@Schema(description = "修改用户邮箱")
public class UserUpdateEmailDto implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;
    
    @Schema(description = "用户id（由网关按登录态注入，请求体中的值会被忽略）")
    private Long id;
    
    @Schema(description = "邮箱")
    @NotBlank
    private String email;
    
}