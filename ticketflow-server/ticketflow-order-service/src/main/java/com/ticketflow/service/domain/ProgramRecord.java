package com.ticketflow.service.domain;

import lombok.Data;

import java.util.List;

/**
 * Redis节目操作记录。记录对Redis中节目维度数据的变更操作。
 * <p>
 * {@code orderNumber} / {@code userId} 是新增字段：只有「下单」流水会写，
 * 用来支持孤儿锁座回收反查订单（见 program-service 的 ProgramRecordOrphanScanner）。
 * 本次改动之前写入的老流水没有这两个字段，反序列化后为 null，回收器会跳过它们。
 */
@Data
public class ProgramRecord {

    private Long timestamp;

    private String recordType;

    /** 下单流水写入的订单号；其它类型的流水为 null。 */
    private Long orderNumber;

    /** 下单流水写入的用户 id；其它类型的流水为 null。 */
    private Long userId;

    private List<TicketCategoryRecord> ticketCategoryRecordList;
}
