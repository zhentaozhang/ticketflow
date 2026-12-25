package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 用户退出登录 dto
 */
@Data
@Schema(description = "用户退出登录")
public class UserLogoutDto {

    @Schema(description = "渠道code 0001:pc网站")
    @NotBlank
    private String code;

    @Schema(description = "token")
    @NotBlank
    private String token;
}