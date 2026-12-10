package com.ticketflow.mapper;

import com.ticketflow.service.domain.OrderProgramSyncRecord;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.Date;
import java.util.List;

/**
 * 节目数据同步 outbox（独立表，按 order_number 分片）。
 * <p>
 * 入队与订单状态 CAS 在同一个本地事务里；旧 {@code d_order.program_sync_*} 列在迁移期
 * 通过 {@link #updateLegacyEnqueue} 双写，供旧版本和差异扫描兼容。
 */
public interface OrderProgramSyncMapper {

    /**
     * 入队：把订单行标记为"待同步"并写入 payload。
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
     * 迁移期双写旧列，供旧版本实例和 selectTerminalWithoutSync 兼容。
     */
    @Update("UPDATE d_order SET program_sync_status = 1, "
            + "program_sync_attempts = 0, "
            + "program_sync_next_time = #{nextTime}, "
            + "program_sync_payload = #{payload}, "
            + "program_sync_error = NULL, "
            + "edit_time = NOW() "
            + "WHERE order_number = #{orderNumber} AND status = 1")
    int updateLegacyEnqueue(@Param("orderNumber") Long orderNumber,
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

    /** 迁移期同步旧列状态，供差异扫描和数据治理使用。 */
    @Update("UPDATE d_order SET program_sync_status = 2, program_sync_error = NULL, edit_time = NOW() "
            + "WHERE order_number = #{orderNumber} AND status = 1")
    int markLegacyDone(@Param("orderNumber") Long orderNumber);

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

    @Update("UPDATE d_order SET program_sync_status = 1, "
            + "program_sync_attempts = #{attempts}, "
            + "program_sync_next_time = #{nextTime}, "
            + "program_sync_error = #{error}, "
            + "edit_time = NOW() "
            + "WHERE order_number = #{orderNumber} AND status = 1")
    int markLegacyRetry(@Param("orderNumber") Long orderNumber,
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

    @Update("UPDATE d_order SET program_sync_status = 3, "
            + "program_sync_attempts = #{attempts}, "
            + "program_sync_error = #{error}, "
            + "edit_time = NOW() "
            + "WHERE order_number = #{orderNumber} AND status = 1")
    int markLegacyDead(@Param("orderNumber") Long orderNumber,
                       @Param("attempts") Integer attempts,
                       @Param("error") String error);

    /**
     * 差异扫描：终态订单（已支付/已取消）却没有走过同步登记的 V2 订单。
     * 正常链路里这类行不应该存在，出现即说明入队环节漏了，需要人工按订单核实节目服务 DB。
     */
    @Select("SELECT order_number AS orderNumber FROM d_order "
            + "WHERE program_sync_status = 0 AND status = 1 "
            + "AND order_status IN (2, 3) "
            + "AND order_version = #{orderVersion} "
            + "AND edit_time >= #{from} AND edit_time <= #{to} "
            + "LIMIT #{limit}")
    List<Long> selectTerminalWithoutSync(@Param("orderVersion") Integer orderVersion,
                                        @Param("from") Date from,
                                        @Param("to") Date to,
                                        @Param("limit") int limit);
}
