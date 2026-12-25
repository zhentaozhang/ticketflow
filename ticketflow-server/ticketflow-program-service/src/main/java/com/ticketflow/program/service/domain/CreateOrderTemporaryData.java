package com.ticketflow.program.service.domain;

import com.ticketflow.contract.domain.PurchaseSeat;
import lombok.AllArgsConstructor;
import lombok.Data;

import java.util.List;

/**
 * 创建订单临时数据。下单过程中用于暂存中间数据的领域对象。
 */
@Data
@AllArgsConstructor
public class CreateOrderTemporaryData {

    /**
     * 记录id
     */
    private Long identifierId;

    /**
     * 在下单 Lua 之前生成的订单号。
     * <p>
     * 订单号必须早于锁座生成，Redis 锁座归属和 Kafka 建单消息才能使用同一个值。
     */
    private Long orderNumber;
    
    /**
     * 购买的座位
     */
    private List<PurchaseSeat> purchaseSeatList;
   
}
