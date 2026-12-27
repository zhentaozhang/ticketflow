/*
 *Copyright © 2018 anji-plus
 *安吉加加信息技术有限公司
 *http://www.anji-plus.com
 *All rights reserved.
 */
package com.ticketflow.captcha.model.vo;

import lombok.Data;

import java.io.Serializable;

/**
 * 滑块验证码请求/响应 VO。
 * 只保留 blockPuzzle 实际读写的字段。
 */
@Data
public class CaptchaVO implements Serializable {

    /** 验证码 id（blockPuzzle 实现未使用，保留字段兼容请求体）。 */
    private String captchaId;

    /** 验证码类型（前端会传，服务端按配置选择实现，仅用于兼容请求体）。 */
    private String captchaType;

    private String secretKey;

    /** 原生图片 base64。 */
    private String originalImageBase64;

    /** 滑块图片 base64。 */
    private String jigsawImageBase64;

    /** 点坐标（base64 加密传输）。 */
    private String pointJson;

    /** 每次请求的验证码唯一标识。 */
    private String token;

    /** 校验结果。 */
    private Boolean result;

    /** 后台二次校验参数。 */
    private String captchaVerification;
}