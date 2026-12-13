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

    /**
     * 验证码凭据 id（由 /user/captcha/check/need 下发）。
     * <p>
     * 登录也有验证码，且默认强制（{@code ticketflow.captcha.always-verify=1}）。
     * 以前只有注册校验验证码，登录只有「错误计数超过阈值就拒」——那是失败后惩罚，
     * 挡不住撞库：攻击者换手机号继续试，每个号都没超过阈值，全程不需要人机校验。
     */
    @Schema(description = "验证码凭据id，调用 /user/captcha/check/need 获取")
    private String captchaId;

    /**
     * 验证码二次校验票据（滑块的 verification）。
     */
    @Schema(description = "验证码二次校验票据")
    private String captchaVerification;
}