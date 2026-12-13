package com.ticketflow.strategy;

import com.ticketflow.dto.ProgramOrderCreateDto;

/**
 * 节目订单创建策略接口。
 * <p>
 * 当前只注册 V2 实现；V1 仅作为历史订单数据语义保留。
 * ProgramOrderController 根据客户端传入的版本号路由到对应的策略。
 * <p>
 * 版本演化：
 * V1 — @ServiceLock 注解，粗粒度整节目加锁，实现最简单但并发最低
 * V2 — 异步 + Kafka，createNewAsyncAfterLock 将订单创建发往 Kafka，性能最高
 **/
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
