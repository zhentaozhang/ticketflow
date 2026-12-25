package com.ticketflow.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticketflow.order.entity.WaitlistOrder;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Date;
import java.util.List;

/**
 * 候补订单表 Mapper。
 */
public interface WaitlistOrderMapper extends BaseMapper<WaitlistOrder> {

    @Select("SELECT * FROM d_waitlist_order WHERE waitlist_status = 1 "
            + "AND expire_time < #{now} ORDER BY expire_time ASC LIMIT #{limit}")
    List<WaitlistOrder> selectExpired(@Param("now") Date now, @Param("limit") int limit);
}
