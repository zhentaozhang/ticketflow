package com.ticketflow.program.strategy;

import com.ticketflow.contract.dto.ProgramOrderCreateDto;

/**
 * 节目订单创建策略接口。
 * <p>
 * 当前只注册 V2 实现；V1 仅用于解析存量订单落库的版本值。
 * ProgramOrderController 根据客户端传入的版本号路由到对应的策略。
 */
public interface ProgramOrderStrategy {

    /**
     * 创建订单
     *
     * @param programOrderCreateDto 订单参数
     * @return 订单编号
     *
     */
    String createOrder(ProgramOrderCreateDto programOrderCreateDto);

    /**
     * 获取版本号
     *
     * @return 版本号
     *
     */
    String version();
}
