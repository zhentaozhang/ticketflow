package com.ticketflow.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 用户登录 dto
 */
@Data
@Schema(description = "用户登录")
public class UserLoginDto {

    @Schema(description = "渠道code 0001:pc网站")
    @NotBlank
    private String code;

    @Schema(description = "用户手机号")
    private String mobile;

    @Schema(description = "用户邮箱")
    private String email;

    @Schema(description = "密码")
    @NotBlank
    private String password;
}