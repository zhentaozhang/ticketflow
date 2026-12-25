package com.ticketflow.order.service.domain;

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

    public void addCreated(Long orderNumber) {
        createdOrderNumbers.add(orderNumber);
    }

    public void addDuplicate(Long orderNumber) {
        duplicateOrderNumbers.add(orderNumber);
    }

    public int createdCount() {
        return createdOrderNumbers.size();
    }
}
