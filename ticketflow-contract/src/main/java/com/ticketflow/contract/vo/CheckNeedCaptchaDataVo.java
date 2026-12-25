package com.ticketflow.contract.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 是否需要进行校验验证码 vo
 */
@Data
@Schema(description = "是否需要进行校验验证码")
public class CheckNeedCaptchaDataVo {
    
    @Schema(description = "是否需要验证码 true:是 false:否")
    private Boolean verifyCaptcha;
    
    @Schema(description = "唯一标识id，用户注册接口需要传入此id")
    private Long captchaId;
}
