package com.ticketflow.api;

import com.ticketflow.enums.BaseCode;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serializable;

/**
 * 统一响应体：{@code {"code":0,"message":"OK","data":{}}}。
 * <p>
 * code 为 0 表示成功，其余为失败；失败时 code/message 用 {@link BaseCode} 或调用方自定。
 * 构造器私有，只能用 ok/error 静态工厂创建，保证响应创建方式唯一。
 *
 * @param <T> 响应数据类型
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

    /**
     * 稳定不变的字符串错误标识（{@link BaseCode#getReason()}），成功时为 {@code "ok"}。
     * <p>
     * 新增字段是<b>加法</b>：老客户端忽略它、行为不变；新客户端可以据此判类，
     * 而不必硬编码数字码。数字码若调整，reason 保持不变。
     */
    @Schema(description = "错误标识（稳定字符串，如 gateway.rate.limited）")
    private String reason;

    /**
     * 错误类别（决定客户端该怎么做）：par, not_found, conflict, auth, concurrency,
     * dependency, inconsistency, route, internal。
     * <p>
     * 与 {@link #reason} 同为加法字段。前端判断"要不要重试""要不要跳登录"应优先读它。
     */
    @Schema(description = "错误类别：param/not_found/conflict/auth/concurrency/dependency/…")
    private String category;

    private ApiResponse() {
    }

    /**
     * 指定错误码与错误信息。
     *
     * @param code    错误码
     * @param message 错误信息
     * @param <T>     响应数据类型
     * @return 错误响应
     */
    public static <T> ApiResponse<T> error(Integer code, String message) {
        ApiResponse<T> apiResponse = new ApiResponse<T>();
        apiResponse.code = code;
        apiResponse.message = message;
        apiResponse.fillReasonAndCategory(code);
        return apiResponse;
    }

    /**
     * 只给错误信息，错误码固定为 {@link BaseCode#SYSTEM_ERROR}。
     *
     * @param message 错误信息
     * @param <T>     响应数据类型
     * @return 错误响应
     */
    public static <T> ApiResponse<T> error(String message) {
        ApiResponse<T> apiResponse = new ApiResponse<T>();
        apiResponse.code = BaseCode.SYSTEM_ERROR.getCode();
        apiResponse.message = message;
        return apiResponse;
    }

    /**
     * 错误响应并携带业务数据，data 用于放参数校验错误详情一类的附加信息。
     *
     * @param code 错误码
     * @param data 附加数据
     * @param <T>  数据类型
     * @return 错误响应
     */
    public static <T> ApiResponse<T> error(Integer code, T data) {
        ApiResponse<T> apiResponse = new ApiResponse<T>();
        apiResponse.code = code;
        apiResponse.data = data;
        apiResponse.fillReasonAndCategory(code);
        return apiResponse;
    }

    /**
     * 由 {@link BaseCode} 取 code 与 message。
     *
     * @param baseCode 错误码枚举
     * @param <T>      响应数据类型
     * @return 错误响应
     */
    public static <T> ApiResponse<T> error(BaseCode baseCode) {
        ApiResponse<T> apiResponse = new ApiResponse<T>();
        apiResponse.code = baseCode.getCode();
        apiResponse.message = baseCode.getMsg();
        apiResponse.reason = baseCode.getReason();
        apiResponse.category = baseCode.getCategory().name().toLowerCase();
        return apiResponse;
    }

    /**
     * 由 {@link BaseCode} 取 code 与 message，并携带业务数据。
     *
     * @param baseCode 错误码枚举
     * @param data     附加数据
     * @param <T>      数据类型
     * @return 错误响应
     */
    public static <T> ApiResponse<T> error(BaseCode baseCode, T data) {
        ApiResponse<T> apiResponse = new ApiResponse<T>();
        apiResponse.code = baseCode.getCode();
        apiResponse.message = baseCode.getMsg();
        apiResponse.data = data;
        apiResponse.reason = baseCode.getReason();
        apiResponse.category = baseCode.getCategory().name().toLowerCase();
        return apiResponse;
    }

    /**
     * 兜底系统错误（{@link BaseCode#SYSTEM_ERROR}）。
     *
     * @param <T> 响应数据类型
     * @return 错误响应
     */
    public static <T> ApiResponse<T> error() {
        ApiResponse<T> apiResponse = new ApiResponse<T>();
        apiResponse.code = BaseCode.SYSTEM_ERROR.getCode();
        apiResponse.message = BaseCode.SYSTEM_ERROR.getMsg();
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
     * 用码值回填 reason / category（未知码按 internal 处理）。
     */
    private void fillReasonAndCategory(Integer code) {
        BaseCode known = BaseCode.getRc(code);
        if (known != null) {
            this.reason = known.getReason();
            this.category = known.getCategory().name().toLowerCase();
            return;
        }
        BaseCode.Category category = BaseCode.categoryOf(code);
        this.category = category.name().toLowerCase();
        this.reason = "unknown." + (code == null ? "null" : code);
    }

    /**
     * 是否失败（空安全）：code 为空也算失败。
     *
     * @return true = code 非 0 或为空
     */
    public boolean isFailure() {
        return !isSuccess();
    }

    /**
     * 成功且无返回数据。
     *
     * @param <T> 响应数据类型
     * @return 成功响应
     */
    public static <T> ApiResponse<T> ok() {
        ApiResponse<T> apiResponse = new ApiResponse<T>();
        apiResponse.code = 0;
        apiResponse.reason = BaseCode.SUCCESS.getReason();
        return apiResponse;
    }

    /**
     * 成功并携带业务数据。
     *
     * @param t   业务数据
     * @param <T> 数据类型
     * @return 成功响应
     */
    public static <T> ApiResponse<T> ok(T t) {
        ApiResponse<T> apiResponse = new ApiResponse<T>();
        apiResponse.code = 0;
        apiResponse.reason = BaseCode.SUCCESS.getReason();
        apiResponse.setData(t);
        return apiResponse;
    }
}