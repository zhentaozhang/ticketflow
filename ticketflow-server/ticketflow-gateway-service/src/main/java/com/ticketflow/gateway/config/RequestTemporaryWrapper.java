package com.ticketflow.gateway.config;

import lombok.Data;

import java.util.Map;

/**
 * 请求临时包装。网关层用于暂存请求解析过程中的中间头数据。
 */
@Data
public class RequestTemporaryWrapper {

    private Map<String, String> map;
}
