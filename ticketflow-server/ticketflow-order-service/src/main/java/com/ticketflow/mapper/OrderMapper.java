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

    /*
     * 已移除 selectPaidWithoutTickets：它是「整单无票」判据，而补票任务现在扫的是
     * 「最近已支付的订单 + 应用侧比对票数」（见 selectRecentPaidOrders），一条都不漏。
     * 保留它会留下第二个判据来源，容易让人以为"补票只补整单无票"。
     */

    /**
     * 已支付、且在给定窗口内可扫的订单（供补票任务逐单核对票数）。
     * <p>
     * 这里刻意<b>只做单表查询</b>，票数/购票人数的一致性由调用方在 Java 侧比对：
     * d_order、d_ticket、d_order_ticket_user 虽然在 bindingTables 里同组，但"票数少于购票人数"
     * 用关联子查询表达时，分片改写后的行为没有 IT 覆盖 —— 一旦路由不成立就会静默返回空集，
     * 比"漏扫"更危险（看起来跑了、其实永远扫不到）。
     * 单表 + 应用侧比对虽然多两次点查（都带 order_number 分片键），但结果是可验证的。
     */
    @Select("SELECT o.* FROM d_order o "
            + "WHERE o.order_status = 3 AND o.status = 1 "
            + "AND (o.pay_order_time >= #{from} OR (o.pay_order_time IS NULL AND o.create_order_time >= #{from})) "
            + "ORDER BY o.pay_order_time ASC LIMIT #{limit}")
    List<Order> selectRecentPaidOrders(@Param("from") Date from, @Param("limit") int limit);

    /**
     * 批量查重：同一物理库、同一批订单号中已经落库的订单号。
     */
    @Select("<script>"
            + "SELECT order_number FROM d_order WHERE order_number IN "
            + "<foreach collection='orderNumbers' item='it' open='(' separator=',' close=')'>#{it}</foreach>"
            + "</script>")
    List<Long> selectExistingOrderNumbers(@Param("orderNumbers") List<Long> orderNumbers);
}