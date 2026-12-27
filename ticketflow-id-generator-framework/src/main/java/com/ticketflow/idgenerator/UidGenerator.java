package com.ticketflow.idgenerator;

/**
 * 分布式 ID 生成器。
 * <p>
 * getUid() 生成普通 64 位 ID；getOrderNumber(userId) 生成带用户基因位的订单号。
 */
public interface UidGenerator {

    /**
     * 生成普通 64 位雪花 ID。
     *
     * @return 唯一 ID
     */
    long getUid();

    /**
     * 生成带用户基因位的订单号（低 6 位包含 userId 基因，保证订单与用户路由到同一分片）。
     *
     * @param userId 用户 id
     * @return 订单号
     */
    long getOrderNumber(long userId);
}
