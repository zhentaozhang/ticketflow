package com.ticketflow.common;

import com.ticketflow.enums.BaseCode;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serializable;

/**
 * 统一响应体：{@code {"code":0,"message":"OK","data":{}}}。
 * <p>
 * code 为 0 表示成功，其余为失败；失败时 code/message 用 {@link BaseCode} 或调用方自定。
 * 构造器私有，只能用 ok/error 静态工厂创建，保证响应创建方式唯一。
 */
@Data
@Schema(description = "数据响应规范结构")
public class ApiResponse<T> implements Serializable {

    @Schema(description = "响应码 0:成功 其余:失败")
    private Integer code;

    @Schema(description = "错误信息")
    private String message;

    @Schema(description = "响应的具体数据")
    private T data;

    private ApiResponse() {
    }

    /**
     * 指定错误码与错误信息。
     */
    public static <T> ApiResponse<T> error(Integer code, String message) {
        ApiResponse<T> apiResponse = new ApiResponse<T>();
        apiResponse.code = code;
        apiResponse.message = message;
        return apiResponse;
    }

    /**
     * 只给错误信息，错误码固定 -100。
     */
    public static <T> ApiResponse<T> error(String message) {
        ApiResponse<T> apiResponse = new ApiResponse<T>();
        apiResponse.code = -100;
        apiResponse.message = message;
        return apiResponse;
    }

    /**
     * 错误响应并携带业务数据，data 用于放参数校验错误详情一类的附加信息。
     */
    public static <T> ApiResponse<T> error(Integer code, T data) {
        ApiResponse<T> apiResponse = new ApiResponse<T>();
        apiResponse.code = code;
        apiResponse.data = data;
        return apiResponse;
    }

    /**
     * 由 {@link BaseCode} 取 code 与 message。
     */
    public static <T> ApiResponse<T> error(BaseCode baseCode) {
        ApiResponse<T> apiResponse = new ApiResponse<T>();
        apiResponse.code = baseCode.getCode();
        apiResponse.message = baseCode.getMsg();
        return apiResponse;
    }

    /**
     * 由 {@link BaseCode} 取 code 与 message，并携带业务数据。
     */
    public static <T> ApiResponse<T> error(BaseCode baseCode, T data) {
        ApiResponse<T> apiResponse = new ApiResponse<T>();
        apiResponse.code = baseCode.getCode();
        apiResponse.message = baseCode.getMsg();
        apiResponse.data = data;
        return apiResponse;
    }

    /**
     * 兜底系统错误：code -100，message「系统错误，请稍后重试!」。
     */
    public static <T> ApiResponse<T> error() {
        ApiResponse<T> apiResponse = new ApiResponse<T>();
        apiResponse.code = -100;
        apiResponse.message = "系统错误，请稍后重试!";
        return apiResponse;
    }

    /**
     * 是否成功（空安全）。
     * <p>
     * {@code code} 是 {@code Integer} 且没有默认值：下游返回 200 + 空体、或反序列化出 code=null 时，
     * 调用方写的 {@code resp.getCode().equals(...)} 会抛 NPE —— 语义从"下游返回异常"
     * 变成"本地代码 bug"，重试/死信分类也会因此走错分支。统一用本方法判成功。
     *
     * @return true = code 明确等于 0
     */
    public boolean isSuccess() {
        return code != null && code == 0;
    }

    /**
     * 是否失败（空安全）：code 为空也算失败。
     */
    public boolean isFailure() {
        return !isSuccess();
    }

    /**
     * 成功且无返回数据。
     */
    public static <T> ApiResponse<T> ok() {
        ApiResponse<T> apiResponse = new ApiResponse<T>();
        apiResponse.code = 0;
        return apiResponse;
    }

    /**
     * 成功并携带业务数据。
     */
    public static <T> ApiResponse<T> ok(T t) {
        ApiResponse<T> apiResponse = new ApiResponse<T>();
        apiResponse.code = 0;
        apiResponse.setData(t);
        return apiResponse;
    }
}