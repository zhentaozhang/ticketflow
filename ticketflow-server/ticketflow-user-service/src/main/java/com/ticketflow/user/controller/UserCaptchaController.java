package com.ticketflow.user.controller;

import com.ticketflow.captcha.model.common.ResponseModel;
import lombok.RequiredArgsConstructor;
import com.ticketflow.captcha.model.vo.CaptchaVO;
import com.ticketflow.api.ApiResponse;
import com.ticketflow.user.service.UserCaptchaService;
import com.ticketflow.user.vo.CheckNeedCaptchaDataVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 验证码 API——滑块验证码获取与校验
 */
@RestController
@RequestMapping("/user/captcha")
@Tag(name = "captcha", description = "验证码")
@RequiredArgsConstructor
public class UserCaptchaController {
    
    private final UserCaptchaService userCaptchaService;
    /**
     * 判断当前请求是否需要滑块验证码：按身份（登录用户 / 渠道）统计时间窗内操作次数并返回 captchaId。
     */
    @Operation(summary  = "检查是否需要验证码")
    @PostMapping(value = "/check/need")
    public ApiResponse<CheckNeedCaptchaDataVo> checkNeedCaptcha(){
        return ApiResponse.ok(userCaptchaService.checkNeedCaptcha());
    }
    
    /**
     * 生成滑块验证码（底图与滑块图 Base64、token）。
     */
    @Operation(summary  = "获取验证码")
    @PostMapping(value = "/get")
    public ResponseModel getCaptcha(@RequestBody CaptchaVO captchaVO){
        return userCaptchaService.getCaptcha(captchaVO);
    }
    
    /**
     * 校验滑块坐标（一次性消费）；通过后返回二次校验凭据 {@code captchaVerification}。
     */
    @Operation(summary  = "验证验证码")
    @PostMapping(value = "/verify")
    public ResponseModel verifyCaptcha(@RequestBody CaptchaVO captchaVO){
        return userCaptchaService.verifyCaptcha(captchaVO);
    }
}
