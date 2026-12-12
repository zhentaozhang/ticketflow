-- Gate 4：锁座归属/活跃退票/查询索引补齐
--
-- 目标：
-- 1) d_order_lock_record 增加 lock_status，区分 LOCKED / RELEASED / SOLD；
-- 2) d_order_refund_apply 增加活跃申请唯一键，阻止并发重复申请；
-- 3) 补齐退款确认、节目对账、票档查询和消息消费记录索引。
--
-- 本脚本只加列/索引，不删数据。可重复执行。
-- 注意：活跃退票唯一键要求存量数据没有同一订单的多条 PENDING/REFUNDING/SUCCESS 申请；
-- 若存在重复，ALTER 会失败，需先人工合并重复申请后重跑（宁可失败，不静默删数据）。

DROP PROCEDURE IF EXISTS tf_add_column_if_absent;
DROP PROCEDURE IF EXISTS tf_add_index_if_absent;

DELIMITER //
CREATE PROCEDURE tf_add_column_if_absent(
    IN p_schema VARCHAR(64),
    IN p_table VARCHAR(64),
    IN p_column VARCHAR(64),
    IN p_definition VARCHAR(1024)
)
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.schemata WHERE schema_name = p_schema)
       AND EXISTS (SELECT 1 FROM information_schema.tables
                   WHERE table_schema = p_schema AND table_name = p_table)
       AND NOT EXISTS (SELECT 1 FROM information_schema.columns
                       WHERE table_schema = p_schema AND table_name = p_table AND column_name = p_column) THEN
        SET @ddl = CONCAT('ALTER TABLE `', p_schema, '`.`', p_table, '` ADD COLUMN `', p_column, '` ', p_definition);
        PREPARE stmt FROM @ddl;
        EXECUTE stmt;
        DEALLOCATE PREPARE stmt;
    END IF;
END //

CREATE PROCEDURE tf_add_index_if_absent(
    IN p_schema VARCHAR(64),
    IN p_table VARCHAR(64),
    IN p_index VARCHAR(64),
    IN p_columns VARCHAR(255),
    IN p_unique TINYINT
)
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.schemata WHERE schema_name = p_schema)
       AND EXISTS (SELECT 1 FROM information_schema.tables
                   WHERE table_schema = p_schema AND table_name = p_table)
       AND NOT EXISTS (SELECT 1 FROM information_schema.statistics
                       WHERE table_schema = p_schema AND table_name = p_table AND index_name = p_index) THEN
        SET @ddl = CONCAT('ALTER TABLE `', p_schema, '`.`', p_table, '` ADD ',
                          IF(p_unique = 1, 'UNIQUE ', ''), 'INDEX `', p_index, '` (', p_columns, ')');
        PREPARE stmt FROM @ddl;
        EXECUTE stmt;
        DEALLOCATE PREPARE stmt;
    END IF;
END //
DELIMITER ;

-- program 库：锁座状态
CALL tf_add_column_if_absent('ticketflow_program_0', 'd_order_lock_record_0', 'lock_status',
    "tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:LOCKED 2:RELEASED 3:SOLD'");
CALL tf_add_column_if_absent('ticketflow_program_0', 'd_order_lock_record_1', 'lock_status',
    "tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:LOCKED 2:RELEASED 3:SOLD'");
CALL tf_add_column_if_absent('ticketflow_program_1', 'd_order_lock_record_0', 'lock_status',
    "tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:LOCKED 2:RELEASED 3:SOLD'");
CALL tf_add_column_if_absent('ticketflow_program_1', 'd_order_lock_record_1', 'lock_status',
    "tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:LOCKED 2:RELEASED 3:SOLD'");

-- program 库：座位当前锁定订单号（G3 释放 CAS）
CALL tf_add_column_if_absent('ticketflow_program_0', 'd_seat_0', 'lock_order_number',
    "bigint DEFAULT NULL COMMENT '当前锁定订单号'");
CALL tf_add_column_if_absent('ticketflow_program_0', 'd_seat_1', 'lock_order_number',
    "bigint DEFAULT NULL COMMENT '当前锁定订单号'");
CALL tf_add_column_if_absent('ticketflow_program_1', 'd_seat_0', 'lock_order_number',
    "bigint DEFAULT NULL COMMENT '当前锁定订单号'");
CALL tf_add_column_if_absent('ticketflow_program_1', 'd_seat_1', 'lock_order_number',
    "bigint DEFAULT NULL COMMENT '当前锁定订单号'");

-- program 库：查询索引
CALL tf_add_index_if_absent('ticketflow_program_0', 'd_ticket_category_0', 'idx_ticket_category_program', '`program_id`,`status`', 0);
CALL tf_add_index_if_absent('ticketflow_program_0', 'd_ticket_category_1', 'idx_ticket_category_program', '`program_id`,`status`', 0);
CALL tf_add_index_if_absent('ticketflow_program_1', 'd_ticket_category_0', 'idx_ticket_category_program', '`program_id`,`status`', 0);
CALL tf_add_index_if_absent('ticketflow_program_1', 'd_ticket_category_1', 'idx_ticket_category_program', '`program_id`,`status`', 0);
CALL tf_add_index_if_absent('ticketflow_program_0', 'd_program_0', 'idx_program_list',
    '`program_status`,`prime`,`area_id`,`parent_program_category_id`,`high_heat`,`issue_time`', 0);
CALL tf_add_index_if_absent('ticketflow_program_0', 'd_program_1', 'idx_program_list',
    '`program_status`,`prime`,`area_id`,`parent_program_category_id`,`high_heat`,`issue_time`', 0);
CALL tf_add_index_if_absent('ticketflow_program_1', 'd_program_0', 'idx_program_list',
    '`program_status`,`prime`,`area_id`,`parent_program_category_id`,`high_heat`,`issue_time`', 0);
CALL tf_add_index_if_absent('ticketflow_program_1', 'd_program_1', 'idx_program_list',
    '`program_status`,`prime`,`area_id`,`parent_program_category_id`,`high_heat`,`issue_time`', 0);

-- order 库：订单节目对账索引 + 活跃退票唯一键 + 退款确认索引
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_0', 'idx_order_pay_time', '`order_status`,`pay_order_time`', 0);
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_1', 'idx_order_pay_time', '`order_status`,`pay_order_time`', 0);
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_2', 'idx_order_pay_time', '`order_status`,`pay_order_time`', 0);
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_3', 'idx_order_pay_time', '`order_status`,`pay_order_time`', 0);
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_4', 'idx_order_pay_time', '`order_status`,`pay_order_time`', 0);
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_5', 'idx_order_pay_time', '`order_status`,`pay_order_time`', 0);
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_6', 'idx_order_pay_time', '`order_status`,`pay_order_time`', 0);
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_7', 'idx_order_pay_time', '`order_status`,`pay_order_time`', 0);
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_0', 'idx_order_pay_time', '`order_status`,`pay_order_time`', 0);
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_1', 'idx_order_pay_time', '`order_status`,`pay_order_time`', 0);
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_2', 'idx_order_pay_time', '`order_status`,`pay_order_time`', 0);
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_3', 'idx_order_pay_time', '`order_status`,`pay_order_time`', 0);
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_4', 'idx_order_pay_time', '`order_status`,`pay_order_time`', 0);
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_5', 'idx_order_pay_time', '`order_status`,`pay_order_time`', 0);
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_6', 'idx_order_pay_time', '`order_status`,`pay_order_time`', 0);
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_7', 'idx_order_pay_time', '`order_status`,`pay_order_time`', 0);
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_program_0', 'idx_order_program_program_status', '`program_id`,`handle_status`', 0);
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_program_1', 'idx_order_program_program_status', '`program_id`,`handle_status`', 0);
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_program_0', 'idx_order_program_program_status', '`program_id`,`handle_status`', 0);
CALL tf_add_index_if_absent('ticketflow_order_1', 'd_order_program_1', 'idx_order_program_program_status', '`program_id`,`handle_status`', 0);

CALL tf_add_column_if_absent('ticketflow_order_0', 'd_order_refund_apply_0', 'active_order_number',
    "bigint GENERATED ALWAYS AS (CASE WHEN `apply_status` IN (1,2,3) THEN `order_number` ELSE NULL END) STORED COMMENT '活跃申请唯一键'");
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_refund_apply_0', 'uk_refund_apply_active_order', '`active_order_number`', 1);
CALL tf_add_index_if_absent('ticketflow_order_0', 'd_order_refund_apply_0', 'idx_refund_apply_status_time', '`apply_status`,`edit_time`', 0);

DELIMITER //
CREATE PROCEDURE tf_apply_refund_apply_indexes(IN p_schema VARCHAR(64))
BEGIN
    DECLARE i INT DEFAULT 0;
    WHILE i < 8 DO
        SET @tbl = CONCAT('d_order_refund_apply_', i);
        CALL tf_add_column_if_absent(p_schema, @tbl, 'active_order_number',
            "bigint GENERATED ALWAYS AS (CASE WHEN `apply_status` IN (1,2,3) THEN `order_number` ELSE NULL END) STORED COMMENT '活跃申请唯一键'");
        CALL tf_add_index_if_absent(p_schema, @tbl, 'uk_refund_apply_active_order', '`active_order_number`', 1);
        CALL tf_add_index_if_absent(p_schema, @tbl, 'idx_refund_apply_status_time', '`apply_status`,`edit_time`', 0);
        SET i = i + 1;
    END WHILE;
END //
DELIMITER ;
CALL tf_apply_refund_apply_indexes('ticketflow_order_0');
CALL tf_apply_refund_apply_indexes('ticketflow_order_1');

-- order 库：节目同步 outbox 独立表（按 order_number 分片，避免扫描 16 张订单表）
CREATE TABLE IF NOT EXISTS `ticketflow_order_0`.`d_order_program_sync_0` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键id',
  `order_number` bigint NOT NULL COMMENT '订单编号（分片键）',
  `sync_status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '0:无需同步 1:待同步 2:已同步 3:死信',
  `attempts` int NOT NULL DEFAULT '0' COMMENT '已尝试次数',
  `next_time` datetime NOT NULL COMMENT '下次允许同步时间',
  `payload` text NOT NULL COMMENT 'ProgramSyncPayload JSON',
  `error` varchar(500) DEFAULT NULL COMMENT '最近一次失败原因',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '编辑时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order_program_sync_order` (`order_number`),
  KEY `idx_order_program_sync_due` (`sync_status`,`next_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='节目数据同步 outbox';
CREATE TABLE IF NOT EXISTS `ticketflow_order_0`.`d_order_program_sync_1`
  LIKE `ticketflow_order_0`.`d_order_program_sync_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_1`.`d_order_program_sync_0`
  LIKE `ticketflow_order_0`.`d_order_program_sync_0`;
CREATE TABLE IF NOT EXISTS `ticketflow_order_1`.`d_order_program_sync_1`
  LIKE `ticketflow_order_0`.`d_order_program_sync_0`;

DELIMITER //
CREATE PROCEDURE tf_backfill_order_program_sync(IN p_schema VARCHAR(64))
BEGIN
    DECLARE source_index INT DEFAULT 0;
    DECLARE target_index INT DEFAULT 0;
    WHILE source_index < 8 DO
        SET target_index = 0;
        WHILE target_index < 2 DO
            SET @source_table = CONCAT('`', p_schema, '`.`d_order_', source_index, '`');
            SET @target_table = CONCAT('`', p_schema, '`.`d_order_program_sync_', target_index, '`');
            SET @backfill_sql = CONCAT(
                'INSERT INTO ', @target_table,
                ' (order_number, sync_status, attempts, next_time, payload, error, create_time, edit_time) ',
                'SELECT order_number, program_sync_status, program_sync_attempts, ',
                'COALESCE(program_sync_next_time, NOW()), program_sync_payload, program_sync_error, ',
                'COALESCE(create_time, NOW()), COALESCE(edit_time, NOW()) FROM ', @source_table,
                ' WHERE program_sync_status IN (1, 2, 3) ',
                'AND program_sync_payload IS NOT NULL ',
                'AND MOD(order_number, 2) = ', target_index,
                ' ON DUPLICATE KEY UPDATE sync_status = VALUES(sync_status), ',
                'attempts = VALUES(attempts), next_time = VALUES(next_time), ',
                'payload = VALUES(payload), error = VALUES(error), edit_time = NOW()');
            PREPARE backfill_stmt FROM @backfill_sql;
            EXECUTE backfill_stmt;
            DEALLOCATE PREPARE backfill_stmt;
            SET target_index = target_index + 1;
        END WHILE;
        SET source_index = source_index + 1;
    END WHILE;
END //
DELIMITER ;
CALL tf_backfill_order_program_sync('ticketflow_order_0');
CALL tf_backfill_order_program_sync('ticketflow_order_1');

-- customize 库：同一消息只取最新消费记录
CALL tf_add_index_if_absent('ticketflow_customize', 'd_message_consumer_record',
    'idx_message_consumer_message_time', '`message_id`,`create_time`', 0);

DROP PROCEDURE IF EXISTS tf_backfill_order_program_sync;
DROP PROCEDURE IF EXISTS tf_apply_refund_apply_indexes;
DROP PROCEDURE IF EXISTS tf_add_index_if_absent;
DROP PROCEDURE IF EXISTS tf_add_column_if_absent;
