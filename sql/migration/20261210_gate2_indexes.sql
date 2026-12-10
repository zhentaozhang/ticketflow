-- Gate 2 索引补齐（T2-1）
--
-- 原则：只加索引，不改字段、不删数据。脚本可重复执行：
-- 先查 information_schema.statistics，已存在同名索引直接跳过。
--
-- 执行方式（任一 MySQL 8 客户端，需要有 ALTER 权限）：
--   mysql -h <host> -u <user> -p < 20261210_gate2_indexes.sql
--
-- 索引与查询的对应关系：
--   d_seat(program_id,ticket_category_id,sell_status)
--     ← 座位三区缓存重建 / 按票档查未售座位
--   d_program_record_task(handle_status,create_time)
--     ← 对账任务扫描待处理记录（handle_status=? and create_time<=?）
--   d_order_ticket_user(user_id,program_id,order_status)
--     ← 用户订单列表 / 限购额度统计
--   d_order_ticket_user_record(order_number,reconciliation_status)
--     ← 对账扫描某订单下未对账流水

DROP PROCEDURE IF EXISTS tf_add_index_if_absent;

DELIMITER //
CREATE PROCEDURE tf_add_index_if_absent(
    IN p_schema VARCHAR(64),
    IN p_table VARCHAR(64),
    IN p_index VARCHAR(64),
    IN p_columns VARCHAR(255)
)
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.schemata WHERE schema_name = p_schema) THEN
        IF NOT EXISTS (SELECT 1
                       FROM information_schema.statistics
                       WHERE table_schema = p_schema
                         AND table_name = p_table
                         AND index_name = p_index) THEN
            SET @ddl = CONCAT('ALTER TABLE `', p_schema, '`.`', p_table, '` ADD INDEX `', p_index, '` (', p_columns, ')');
            PREPARE stmt FROM @ddl;
            EXECUTE stmt;
            DEALLOCATE PREPARE stmt;
        END IF;
    END IF;
END //
DELIMITER ;

-- 节目库
CALL tf_add_index_if_absent('ticketflow_program_0', 'd_seat_0', 'idx_seat_program_category_status', '`program_id`,`ticket_category_id`,`sell_status`');
CALL tf_add_index_if_absent('ticketflow_program_0', 'd_seat_1', 'idx_seat_program_category_status', '`program_id`,`ticket_category_id`,`sell_status`');
CALL tf_add_index_if_absent('ticketflow_program_1', 'd_seat_0', 'idx_seat_program_category_status', '`program_id`,`ticket_category_id`,`sell_status`');
CALL tf_add_index_if_absent('ticketflow_program_1', 'd_seat_1', 'idx_seat_program_category_status', '`program_id`,`ticket_category_id`,`sell_status`');

CALL tf_add_index_if_absent('ticketflow_program_0', 'd_program_record_task_0', 'idx_program_record_task_status_time', '`handle_status`,`create_time`');
CALL tf_add_index_if_absent('ticketflow_program_0', 'd_program_record_task_1', 'idx_program_record_task_status_time', '`handle_status`,`create_time`');
CALL tf_add_index_if_absent('ticketflow_program_1', 'd_program_record_task_0', 'idx_program_record_task_status_time', '`handle_status`,`create_time`');
CALL tf_add_index_if_absent('ticketflow_program_1', 'd_program_record_task_1', 'idx_program_record_task_status_time', '`handle_status`,`create_time`');

-- 订单库
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_ticket_user_0', 'idx_order_ticket_user_user_program_status', '`user_id`,`program_id`,`order_status`');
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_ticket_user_1', 'idx_order_ticket_user_user_program_status', '`user_id`,`program_id`,`order_status`');
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_ticket_user_2', 'idx_order_ticket_user_user_program_status', '`user_id`,`program_id`,`order_status`');
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_ticket_user_3', 'idx_order_ticket_user_user_program_status', '`user_id`,`program_id`,`order_status`');
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_ticket_user_4', 'idx_order_ticket_user_user_program_status', '`user_id`,`program_id`,`order_status`');
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_ticket_user_5', 'idx_order_ticket_user_user_program_status', '`user_id`,`program_id`,`order_status`');
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_ticket_user_6', 'idx_order_ticket_user_user_program_status', '`user_id`,`program_id`,`order_status`');
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_ticket_user_7', 'idx_order_ticket_user_user_program_status', '`user_id`,`program_id`,`order_status`');
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_ticket_user_0', 'idx_order_ticket_user_user_program_status', '`user_id`,`program_id`,`order_status`');
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_ticket_user_1', 'idx_order_ticket_user_user_program_status', '`user_id`,`program_id`,`order_status`');
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_ticket_user_2', 'idx_order_ticket_user_user_program_status', '`user_id`,`program_id`,`order_status`');
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_ticket_user_3', 'idx_order_ticket_user_user_program_status', '`user_id`,`program_id`,`order_status`');
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_ticket_user_4', 'idx_order_ticket_user_user_program_status', '`user_id`,`program_id`,`order_status`');
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_ticket_user_5', 'idx_order_ticket_user_user_program_status', '`user_id`,`program_id`,`order_status`');
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_ticket_user_6', 'idx_order_ticket_user_user_program_status', '`user_id`,`program_id`,`order_status`');
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_ticket_user_7', 'idx_order_ticket_user_user_program_status', '`user_id`,`program_id`,`order_status`');

CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_ticket_user_record_0', 'idx_order_ticket_user_record_order_reconcile', '`order_number`,`reconciliation_status`');
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_ticket_user_record_1', 'idx_order_ticket_user_record_order_reconcile', '`order_number`,`reconciliation_status`');
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_ticket_user_record_2', 'idx_order_ticket_user_record_order_reconcile', '`order_number`,`reconciliation_status`');
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_ticket_user_record_3', 'idx_order_ticket_user_record_order_reconcile', '`order_number`,`reconciliation_status`');
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_ticket_user_record_4', 'idx_order_ticket_user_record_order_reconcile', '`order_number`,`reconciliation_status`');
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_ticket_user_record_5', 'idx_order_ticket_user_record_order_reconcile', '`order_number`,`reconciliation_status`');
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_ticket_user_record_6', 'idx_order_ticket_user_record_order_reconcile', '`order_number`,`reconciliation_status`');
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_ticket_user_record_7', 'idx_order_ticket_user_record_order_reconcile', '`order_number`,`reconciliation_status`');
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_ticket_user_record_0', 'idx_order_ticket_user_record_order_reconcile', '`order_number`,`reconciliation_status`');
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_ticket_user_record_1', 'idx_order_ticket_user_record_order_reconcile', '`order_number`,`reconciliation_status`');
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_ticket_user_record_2', 'idx_order_ticket_user_record_order_reconcile', '`order_number`,`reconciliation_status`');
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_ticket_user_record_3', 'idx_order_ticket_user_record_order_reconcile', '`order_number`,`reconciliation_status`');
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_ticket_user_record_4', 'idx_order_ticket_user_record_order_reconcile', '`order_number`,`reconciliation_status`');
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_ticket_user_record_5', 'idx_order_ticket_user_record_order_reconcile', '`order_number`,`reconciliation_status`');
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_ticket_user_record_6', 'idx_order_ticket_user_record_order_reconcile', '`order_number`,`reconciliation_status`');
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_ticket_user_record_7', 'idx_order_ticket_user_record_order_reconcile', '`order_number`,`reconciliation_status`');

DROP PROCEDURE tf_add_index_if_absent;
