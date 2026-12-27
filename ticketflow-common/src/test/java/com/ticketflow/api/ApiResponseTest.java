package com.ticketflow.api;

import com.ticketflow.enums.BaseCode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 统一响应体测试：成功码固定 0，错误响应保留传入 code/msg，BaseCode 构造时使用枚举码与消息。
 */
class ApiResponseTest {

    @Test
    void errorWithCodeAndData_honorsPassedCode() {
        // 该重载不能硬编码 code=-100，否则传入的 code 会被丢弃
        List<String> argumentErrors = List.of("field1 不能为空");

        ApiResponse<List<String>> response = ApiResponse.error(BaseCode.PARAMETER_ERROR.getCode(), argumentErrors);

        assertEquals(BaseCode.PARAMETER_ERROR.getCode(), response.getCode());
        assertEquals(argumentErrors, response.getData());
    }

    @Test
    void errorWithCodeAndMessage_honorsPassedCode() {
        ApiResponse<String> response = ApiResponse.error(10001, "用户不存在");

        assertEquals(10001, response.getCode()); // 未知码：原样透传
        assertEquals("用户不存在", response.getMessage());
    }

    @Test
    void errorWithMessage_only_keepsDefaultMinus100() {
        ApiResponse<String> response = ApiResponse.error("系统异常");

        assertEquals(BaseCode.SYSTEM_ERROR.getCode(), response.getCode());
        assertEquals("系统异常", response.getMessage());
    }

    @Test
    void errorWithBaseCode_usesEnumCodeAndMsg() {
        ApiResponse<String> response = ApiResponse.error(BaseCode.TOKEN_EXPIRE);

        assertEquals(BaseCode.TOKEN_EXPIRE.getCode(), response.getCode());
        assertEquals("token过期", response.getMessage());
    }

    @Test
    void ok_setsCodeZero() {
        ApiResponse<String> response = ApiResponse.ok();

        assertEquals(0, response.getCode());
        assertNull(response.getData());
    }

    @Test
    void okWithData_setsCodeZeroAndCarriesData() {
        String data = "{\"orderNo\":\"1\"}";

        ApiResponse<String> response = ApiResponse.ok(data);

        assertEquals(0, response.getCode());
        assertEquals(data, response.getData());
    }
}