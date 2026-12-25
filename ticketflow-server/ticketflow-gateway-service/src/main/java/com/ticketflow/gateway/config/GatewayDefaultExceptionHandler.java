package com.ticketflow.gateway.config;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketflow.api.ApiResponse;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.ArgumentException;
import com.ticketflow.exception.TicketFlowFrameException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.web.reactive.error.ErrorWebExceptionHandler;
import org.springframework.core.io.buffer.DataBufferFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Gateway 全局异常处理器，实现 ErrorWebExceptionHandler。
 * 统一拦截所有请求异常，按类型分派：
 *
 *   ResponseStatusException → 404 返回 NOT_FOUND（路径/方法信息），其他状态码返回对应 HTTP 错误描述
 *   TicketFlowFrameException    → 业务码 + 业务消息，HTTP 200（前端按 code 处理）
 *   ArgumentException      → 参数校验失败，携带 ArgumentError 列表
 *   Throwable              → SYSTEM_ERROR，兜底保护
 *
 * 注意：TicketFlowFrameException 和 ArgumentException 走 HTTP 200 响应——
 *       前端统一按 ApiResponse.code 而非 HTTP 状态码做业务判断
 */
@Slf4j
public class GatewayDefaultExceptionHandler implements ErrorWebExceptionHandler {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable ex) {
        ServerHttpResponse response = exchange.getResponse();
        if (response.isCommitted()) {
            // 响应头已发出（流式响应中途失败等），这里既改不了状态码也写不了 body，
            // 只能上抛让容器关闭连接，避免再写一段 JSON 污染响应。
            return Mono.error(ex);
        }
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        boolean businessExceptionFlag = false;
        ApiResponse<?> finalResponse;

        if (ex instanceof ResponseStatusException responseStatusException) {
            if (responseStatusException.getStatusCode() == HttpStatus.NOT_FOUND) {
                String path = exchange.getRequest().getPath().value();
                String methodValue = exchange.getRequest().getMethod().name();
                finalResponse = ApiResponse.error(BaseCode.NOT_FOUND.getCode(),
                        String.format(BaseCode.NOT_FOUND.getMsg(), methodValue, path));
                businessExceptionFlag = true;
            } else {
                log.warn("网关响应状态异常, path={}, status={}",
                        exchange.getRequest().getPath().value(), responseStatusException.getStatusCode(), ex);
                finalResponse = ApiResponse.error(responseStatusException.getStatusCode().value(),
                        responseStatusException.getReason() != null ? responseStatusException.getReason() : "请求异常");
                businessExceptionFlag = true;
            }
        } else if (ex instanceof TicketFlowFrameException ticketFlowFrameException) {
            finalResponse = ApiResponse.error(ticketFlowFrameException.getCode(), ticketFlowFrameException.getMessage());
            businessExceptionFlag = true;
        } else if (ex instanceof ArgumentException ae) {
            ApiResponse<Object> apiResponse = ApiResponse.error(ae.getCode(), ae.getMessage());
            apiResponse.setData(ae.getArgumentErrorList());
            finalResponse = apiResponse;
            businessExceptionFlag = true;
        } else {
            log.error("网关捕获未处理异常, path={}: ", exchange.getRequest().getPath().value(), ex);
            finalResponse = ApiResponse.error(BaseCode.SYSTEM_ERROR);
            // Error（OOM/StackOverflow）不能伪装成业务失败：body 仍返回统一结构，
            // 但 HTTP 状态保持 500，让网关/监控能把它和正常业务拒绝区分开。
            businessExceptionFlag = (ex instanceof Exception);
        }

        if (businessExceptionFlag) {
            response.setStatusCode(HttpStatus.OK);
        } else {
            response.setStatusCode(HttpStatus.INTERNAL_SERVER_ERROR);
        }

        return response
                .writeWith(Mono.fromSupplier(() -> {
                    DataBufferFactory bufferFactory = response.bufferFactory();
                    try {
                        return bufferFactory.wrap(OBJECT_MAPPER.writeValueAsBytes(finalResponse));
                    } catch (JsonProcessingException e) {
                        log.error("response error", e);
                        return bufferFactory.wrap(new byte[0]);
                    }
                }));
    }
}