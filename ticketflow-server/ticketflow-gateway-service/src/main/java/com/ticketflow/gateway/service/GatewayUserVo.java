package com.ticketflow.gateway.service;

import lombok.Data;

/**
 * 网关会话负载。只保留网关实际读取的用户 id；
 * 其余字段在 user-service 的会话快照里，网关不需要。
 * <p>
 * 独立命名为 GatewayUserVo，消除与 ticketflow-contract 中 com.ticketflow.contract.vo.UserVo 的同名类路径冲突。
 */
@Data
public class GatewayUserVo {

    private String id;
}
