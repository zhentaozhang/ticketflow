package com.ticketflow.order.domain;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 订单微批建单结果：新建成功与幂等重复的订单集合。
 */
@Data
public class BatchCreateResult {

    private List<Long> createdOrderNumbers = new ArrayList<>();

    private List<Long> duplicateOrderNumbers = new ArrayList<>();

    /**
     * 记录一笔新建成功的订单号。
     */
    public void addCreated(Long orderNumber) {
        createdOrderNumbers.add(orderNumber);
    }

    /**
     * 记录一笔因已存在而幂等跳过的订单号。
     */
    public void addDuplicate(Long orderNumber) {
        duplicateOrderNumbers.add(orderNumber);
    }

    /**
     * 本轮新建成功的订单数量。
     */
    public int createdCount() {
        return createdOrderNumbers.size();
    }
}
