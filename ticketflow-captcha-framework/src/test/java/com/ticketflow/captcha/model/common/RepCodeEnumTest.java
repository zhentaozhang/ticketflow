package com.ticketflow.captcha.model.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * RepCodeEnum 测试：它的字符串码会被 user-service 映射成 BaseCode
 * （见 UserRegisterCaptchaCheckHandler#toBaseCode），码值一改就是前后端契约变更。
 */
class RepCodeEnumTest {

    @Test
    void 码值与前端约定的字符串一致() {
        assertEquals("0000", RepCodeEnum.SUCCESS.getCode());
        assertEquals("0001", RepCodeEnum.ERROR.getCode());
        assertEquals("0011", RepCodeEnum.NULL_ERROR.getCode());
        assertEquals("6110", RepCodeEnum.API_CAPTCHA_INVALID.getCode());
        assertEquals("6111", RepCodeEnum.API_CAPTCHA_COORDINATE_ERROR.getCode());
        assertEquals("6112", RepCodeEnum.API_CAPTCHA_ERROR.getCode());
        assertEquals("6113", RepCodeEnum.API_CAPTCHA_BASEMAP_NULL.getCode());
    }

    @Test
    void 码值不重复() {
        long distinct = java.util.Arrays.stream(RepCodeEnum.values())
                .map(RepCodeEnum::getCode)
                .distinct()
                .count();
        assertEquals(RepCodeEnum.values().length, distinct);
    }

    @Test
    void parseError把字段名拼进提示并带上码值() {
        ResponseModel model = RepCodeEnum.NULL_ERROR.parseError("secretKey");

        assertEquals("0011", model.getRepCode());
        assertEquals("secretKey不能为空", model.getRepMsg());
    }

    @Test
    void parseError无占位符时保留原描述() {
        ResponseModel model = RepCodeEnum.API_CAPTCHA_INVALID.parseError();

        assertEquals("6110", model.getRepCode());
        assertEquals("验证码已失效，请重新获取", model.getRepMsg());
    }

    @Test
    void getName返回枚举名() {
        assertEquals("SUCCESS", RepCodeEnum.SUCCESS.getName());
    }
}
