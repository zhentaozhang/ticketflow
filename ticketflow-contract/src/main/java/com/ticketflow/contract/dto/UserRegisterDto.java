package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 用户注册 dto
 */
@Data
@Schema(description = "注册用户")
public class UserRegisterDto implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "用户名字")
    private String name;

    @Schema(description = "用户真实名字")
    private String relName;

    @Schema(description = "性别 1:男 2:女")
    private Integer gender;

    @Schema(description = "密码")
    @NotBlank
    private String password;

    @Schema(description = "二次确认的密码")
    @NotBlank
    private String confirmPassword;

    @Schema(description = "手机号")
    @NotBlank
    private String mobile;

    @Schema(description = "是否邮箱认证 1:已验证 0:未验证")
    private Integer mailStatus;

    @Schema(description = "邮箱")
    private String mail;

    @Schema(description = "否实名认证 1:已验证 0:未验证")
    private Integer relAuthenticationStatus;

    @Schema(description = "身份证号码")
    private String idNumber;

    @Schema(description = "captchaId 调用是否需要校验验证码接口返回")
    @NotBlank
    private String captchaId;

    @Schema(description = "二次校验验证码 " + "前端将 校验验证码返回的 token---pointJson 拼接后 使用AES加密 加密的秘钥使用获取验证码返回的secretKey")
    private String captchaVerification;

}