package com.ticketflow.mapper;


import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticketflow.entity.Order;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Date;
import java.util.List;

/**
 * 订单表 Mapper
 */
public interface OrderMapper extends BaseMapper<Order> {
    
    /**
     * 查询账户下购票人数量
     * @param userId 用户id
     * @param programId 节目id
     * @return 结果
     * */
    Integer accountOrderCount(@Param("userId")Long userId,@Param("programId")Long programId);

    /**
     * 已支付但完全没有电子票的订单。出票事务是 all-or-nothing，因此“无票”等价于整单出票失败。
     */
    @Select("SELECT o.* FROM d_order o LEFT JOIN d_ticket t ON t.order_number = o.order_number "
            + "WHERE o.order_status = 3 AND o.status = 1 "
            + "AND (o.pay_order_time >= #{from} OR (o.pay_order_time IS NULL AND o.create_order_time >= #{from})) "
            + "AND t.id IS NULL "
            + "ORDER BY o.pay_order_time ASC LIMIT #{limit}")
    List<Order> selectPaidWithoutTickets(@Param("from") Date from, @Param("limit") int limit);
}
