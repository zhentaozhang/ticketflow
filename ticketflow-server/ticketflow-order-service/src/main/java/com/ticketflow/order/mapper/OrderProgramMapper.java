package com.ticketflow.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticketflow.order.entity.OrderProgram;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 订单节目关联表 Mapper
 */
public interface OrderProgramMapper extends BaseMapper<OrderProgram> {

    /**
     * 按 id 游标分批扫描待对账订单，避免一次把整个节目的订单加载进堆。
     */
    @Select("SELECT * FROM d_order_program "
            + "WHERE program_id = #{programId} AND handle_status = 1 AND id > #{lastId} "
            + "ORDER BY id ASC LIMIT #{limit}")
    List<OrderProgram> selectNoHandleBatch(@Param("programId") Long programId,
                                           @Param("lastId") Long lastId,
                                           @Param("limit") int limit);

    /**
     * 将没有待对账流水的订单节目行直接收敛，避免游标批次里这类行永久占用扫描窗口。
     */
    @Update("<script>"
            + "UPDATE d_order_program SET handle_status = 2 "
            + "WHERE program_id = #{programId} AND handle_status = 1 "
            + "AND order_number IN "
            + "<foreach collection='orderNumbers' item='orderNumber' open='(' separator=',' close=')'>"
            + "#{orderNumber}"
            + "</foreach>"
            + "</script>")
    int markHandled(@Param("programId") Long programId,
                    @Param("orderNumbers") List<Long> orderNumbers);
}
