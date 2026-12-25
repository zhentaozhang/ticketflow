package com.ticketflow.mapper;

import com.ticketflow.service.domain.OrderProgramSyncRecord;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.Date;
import java.util.List;

/**
 * 节目数据同步 outbox（独立表 {@code d_order_program_sync}，按 order_number 分片）。
 * <p>
 * 入队与订单状态 CAS 在同一个本地事务里，所以"状态改了但没入队"不会发生。
 * <p>
 * <b>为什么没有 {@code d_order.program_sync_*} 旧列了</b>：那五列是"新 outbox 上线期间双写、
 * 供旧版本实例读"的过渡设计。本项目未上线，从来不存在读旧列的旧实例，
 * 双写只会让每次入队/收尾多打一次 {@code d_order} 主表（一张 16 分片的热表），
 * 并在两套状态之间制造一致性维护成本。已连同列的 DDL 一并删除，outbox 表是唯一权威。
 */
public interface OrderProgramSyncMapper {

    /**
     * 入队：把订单标记为"待同步"并写入 payload。
     * 与订单状态 CAS 在同一个本地事务中执行，所以"状态改了但没入队"不会发生。
     */
    @Insert("INSERT INTO d_order_program_sync "
            + "(order_number, sync_status, attempts, next_time, payload, error, create_time, edit_time) "
            + "VALUES (#{orderNumber}, 1, 0, #{nextTime}, #{payload}, NULL, NOW(), NOW()) "
            + "ON DUPLICATE KEY UPDATE sync_status = 1, attempts = 0, next_time = VALUES(next_time), "
            + "payload = VALUES(payload), error = NULL, edit_time = NOW()")
    int enqueue(@Param("orderNumber") Long orderNumber,
                @Param("nextTime") Date nextTime,
                @Param("payload") String payload);

    /**
     * 扫描到期的待同步记录。
     * 独立 outbox 只有 2 张物理表，仍用 limit 和 idx_order_program_sync_due 控制成本。
     */
    @Select("SELECT order_number AS orderNumber, "
            + "attempts AS attempts, "
            + "payload AS payload "
            + "FROM d_order_program_sync "
            + "WHERE sync_status = 1 "
            + "AND next_time <= #{now} "
            + "ORDER BY next_time ASC "
            + "LIMIT #{limit}")
    List<OrderProgramSyncRecord> selectDue(@Param("now") Date now, @Param("limit") int limit);

    /**
     * 已同步。保留 payload 便于事后追查"这条到底推了什么"，不再扫它。
     */
    @Update("UPDATE d_order_program_sync SET sync_status = 2, error = NULL, edit_time = NOW() "
            + "WHERE order_number = #{orderNumber}")
    int markDone(@Param("orderNumber") Long orderNumber);

    /**
     * 批量标记已推送成功的 outbox 记录（按分片键 IN 路由）。
     */
    @Update("<script>"
            + "UPDATE d_order_program_sync SET sync_status = 2, error = NULL, edit_time = NOW() "
            + "WHERE sync_status = 1 AND order_number IN "
            + "<foreach collection='orderNumbers' item='it' open='(' separator=',' close=')'>#{it}</foreach>"
            + "</script>")
    int markDoneBatch(@Param("orderNumbers") List<Long> orderNumbers);

    /**
     * 排下一轮重试。attempts 是累计已尝试次数，next_time 由退避算法算出。
     */
    @Update("UPDATE d_order_program_sync SET sync_status = 1, "
            + "attempts = #{attempts}, "
            + "next_time = #{nextTime}, "
            + "error = #{error}, "
            + "edit_time = NOW() "
            + "WHERE order_number = #{orderNumber}")
    int markRetry(@Param("orderNumber") Long orderNumber,
                  @Param("attempts") Integer attempts,
                  @Param("nextTime") Date nextTime,
                  @Param("error") String error);

    /**
     * 死信：重试次数用尽，不再自动推进，等人工按 payload 处理。
     */
    @Update("UPDATE d_order_program_sync SET sync_status = 3, "
            + "attempts = #{attempts}, "
            + "error = #{error}, "
            + "edit_time = NOW() "
            + "WHERE order_number = #{orderNumber}")
    int markDead(@Param("orderNumber") Long orderNumber,
                 @Param("attempts") Integer attempts,
                 @Param("error") String error);

    /**
     * 查出已成功且超过保留期的 outbox 订单号（分片安全两步删除的第一步）。
     * <p>
     * ShardingSphere 5.3.2 不支持 {@code DELETE ... LIMIT} 改写，
     * 改为先 {@code SELECT order_number ... LIMIT} 再按分片键 {@code DELETE ... WHERE order_number IN (...)}。
     */
    @Select("SELECT order_number FROM d_order_program_sync "
            + "WHERE sync_status = 2 AND edit_time < #{before} "
            + "LIMIT #{limit}")
    List<Long> selectSyncedOrderNumbersBefore(@Param("before") Date before, @Param("limit") int limit);

    /**
     * 按分片键批量物理删除已成功且超过保留期的 outbox 行（两步删除的第二步）。
     * <p>
     * 只删 {@code sync_status=2}：待同步与死信都还需要人工/定时任务处理，不能动。
     * 用原生 {@code DELETE} 而不是 MyBatis-Plus 的 deleteByIds，避免全局逻辑删除把行继续留在表里。
     */
    @Delete("<script>"
            + "DELETE FROM d_order_program_sync "
            + "WHERE sync_status = 2 AND order_number IN "
            + "<foreach collection='orderNumbers' item='it' open='(' separator=',' close=')'>#{it}</foreach>"
            + "</script>")
    int deleteSyncedByOrderNumbers(@Param("orderNumbers") List<Long> orderNumbers);

    /**
     * 差异扫描：终态订单（已支付/已取消）却没有 outbox 登记行的 V2 订单。
     * <p>
     * 正常链路里这类行不应该存在（入队和状态 CAS 同事务）。真出现说明有写路径绕过了 outbox，
     * 而这些行没有 payload、无法自动重放——只上报，交人工按订单核对节目服务 DB。
     * <p>
     * 用 {@code NOT EXISTS} 而不是 {@code program_sync_status = 0}：outbox 表是唯一权威，
     * 判断"没登记过"就是"outbox 里没有这行"。LEFT JOIN 在分片表上会退化成广播，
     * {@code NOT EXISTS} 能带分片键下推到各自的分片。
     */
    /**
     * 从一批订单号里挑出"节目数据还没收敛"的（outbox 仍有 待同步(1) 或 死信(3)）。
     * <p>
     * 数据治理要用它挡住归档：outbox 行还在、订单行却已被逻辑删除，那笔同步就再也没有归属可查。
     * 判据原本是 {@code d_order.program_sync_status in (0,2)}，旧列删除后改为查 outbox 表。
     * <p>
     * 用 {@code IN (order_number)} 而不是关联子查询：order_number 是分片键，
     * {@code IN} 能精确路由到对应分片；子查询里的限定名在 ShardingSphere 改写后容易出意外。
     */
    @Select("<script>"
            + "SELECT DISTINCT order_number AS orderNumber FROM d_order_program_sync "
            + "WHERE sync_status IN (1, 3) AND order_number IN "
            + "<foreach collection='orderNumbers' item='it' open='(' separator=',' close=')'>#{it}</foreach>"
            + "</script>")
    List<Long> selectUnconverged(@Param("orderNumbers") List<Long> orderNumbers);

    @Select("SELECT o.order_number AS orderNumber FROM d_order o "
            + "WHERE o.status = 1 "
            + "AND o.order_status IN (2, 3) "
            + "AND o.order_version = #{orderVersion} "
            + "AND o.edit_time >= #{from} AND o.edit_time <= #{to} "
            + "AND NOT EXISTS (SELECT 1 FROM d_order_program_sync s "
            + "WHERE s.order_number = o.order_number) "
            + "LIMIT #{limit}")
    List<Long> selectTerminalWithoutSync(@Param("orderVersion") Integer orderVersion,
                                        @Param("from") Date from,
                                        @Param("to") Date to,
                                        @Param("limit") int limit);
}
