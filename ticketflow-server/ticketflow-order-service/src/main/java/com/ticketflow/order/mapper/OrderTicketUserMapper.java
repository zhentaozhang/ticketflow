package com.ticketflow.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticketflow.order.entity.OrderTicketUser;
import com.ticketflow.order.entity.OrderTicketUserAggregate;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 订单-购票人关联表 Mapper
 */
public interface OrderTicketUserMapper extends BaseMapper<OrderTicketUser> {
    
    /**
     * 查询订单下购票人数量
     * @param orderNumberList 参数
     * @return 结果
     */
    List<OrderTicketUserAggregate> selectOrderTicketUserAggregate(@Param("orderNumberList")List<Long> orderNumberList);
}
