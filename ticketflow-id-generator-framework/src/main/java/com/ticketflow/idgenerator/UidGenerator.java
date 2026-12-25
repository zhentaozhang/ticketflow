package com.ticketflow.idgenerator;

/**
 * 分布式 ID 生成器。
 * <p>
 * getUid() 生成普通 64 位 ID；getOrderNumber(userId) 生成带用户基因位的订单号。
 */
public interface UidGenerator {

    long getUid();

    long getOrderNumber(long userId);
}
