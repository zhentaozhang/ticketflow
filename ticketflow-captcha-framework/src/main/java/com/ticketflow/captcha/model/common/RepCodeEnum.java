/*
 *Copyright © 2018 anji-plus
 *安吉加加信息技术有限公司
 *http://www.anji-plus.com
 *All rights reserved.
 */
package com.ticketflow.captcha.model.common;

import java.text.MessageFormat;


/**
 * 滑块验证码应答码枚举——定义验证码服务的返回码和提示信息。
 *
 * 涵盖成功、参数错误、验证失败、数据异常、非法请求等场景
 */
public enum RepCodeEnum {

    /** 0001 - 0099 网关应答码 */
    SUCCESS("0000", "成功"),
    ERROR("0001", "操作失败"),

    /** 参数为空（desc 为带占位符的模板，由 parseError 填充字段名）。 */
    NULL_ERROR("0011", "{0}不能为空"),

    /** 验证码不存在或已使用/过期。 */
    API_CAPTCHA_INVALID("6110", "验证码已失效，请重新获取"),
    /** 滑块坐标与答案不匹配。 */
    API_CAPTCHA_COORDINATE_ERROR("6111", "验证失败"),
    /** 生成验证码失败（切图结果为空等）。 */
    API_CAPTCHA_ERROR("6112", "获取验证码失败,请联系管理员"),
    /** 底图或滑块模板未初始化。 */
    API_CAPTCHA_BASEMAP_NULL("6113", "底图未初始化成功，请检查路径"),
    ;
    private String code;
    private String desc;

    RepCodeEnum(String code, String desc) {
        this.code = code;
        this.desc = desc;
    }
    public String getCode() {
        return code;
    }
    public String getDesc() {
        return desc;
    }
    public String getName(){
        return this.name();
    }

    /**
     * 将入参 fieldNames 与 this.desc 组合成错误信息。
     *
     * @param fieldNames 描述模板的占位参数
     * @return 携带码值与格式化描述的错误响应
     */
    public ResponseModel parseError(Object... fieldNames) {
        ResponseModel errorMessage=new ResponseModel();
        String newDesc = MessageFormat.format(this.desc, fieldNames);

        errorMessage.setRepCode(this.code);
        errorMessage.setRepMsg(newDesc);
        return errorMessage;
    }

}
