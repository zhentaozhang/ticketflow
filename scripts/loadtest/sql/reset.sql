-- =============================================================================
-- 每轮压测前的重置：把 program 100000 恢复到「全部可售、零订单」的已知状态
--
-- 幂等，可反复执行。只动压测节目 100000 的数据，不碰其它节目。
-- 执行：docker exec -i ticketflow-mysql mysql -uroot -p"$MYSQL_ROOT_PASSWORD" < scripts/loadtest/sql/reset.sql
-- =============================================================================
SET NAMES utf8mb4;

-- ---------------------------------------------------------------------------
-- 节目侧：库存、座位、对账任务、锁座幂等记录
-- ---------------------------------------------------------------------------
USE ticketflow_program_0;
DELETE FROM d_program_record_task_0 WHERE program_id = 100000;
UPDATE d_ticket_category_0 SET remain_number = total_number WHERE program_id = 100000;
UPDATE d_seat_0 SET sell_status = 1, lock_order_number = NULL WHERE program_id = 100000;
DELETE FROM d_order_lock_record_0 WHERE program_id = 100000;
DELETE FROM d_order_lock_record_1 WHERE program_id = 100000;

USE ticketflow_program_1;
DELETE FROM d_program_record_task_0 WHERE program_id = 100000;
UPDATE d_ticket_category_0 SET remain_number = total_number WHERE program_id = 100000;
UPDATE d_seat_0 SET sell_status = 1, lock_order_number = NULL WHERE program_id = 100000;
DELETE FROM d_order_lock_record_0 WHERE program_id = 100000;
DELETE FROM d_order_lock_record_1 WHERE program_id = 100000;

-- ---------------------------------------------------------------------------
-- 订单侧：两个物理库 × 8 张分表，按 program_id 清干净
-- 只清数据不重建，压测可反复跑而不用 db-reset（省 2 分钟）
-- ---------------------------------------------------------------------------
USE ticketflow_order_0;
DELETE FROM d_order_0 WHERE program_id = 100000;
DELETE FROM d_order_1 WHERE program_id = 100000;
DELETE FROM d_order_2 WHERE program_id = 100000;
DELETE FROM d_order_3 WHERE program_id = 100000;
DELETE FROM d_order_4 WHERE program_id = 100000;
DELETE FROM d_order_5 WHERE program_id = 100000;
DELETE FROM d_order_6 WHERE program_id = 100000;
DELETE FROM d_order_7 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_0 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_1 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_2 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_3 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_4 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_5 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_6 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_7 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_record_0 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_record_1 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_record_2 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_record_3 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_record_4 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_record_5 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_record_6 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_record_7 WHERE program_id = 100000;
DELETE FROM d_order_program_0 WHERE program_id = 100000;
DELETE FROM d_order_program_1 WHERE program_id = 100000;
-- 同步 outbox 没有 program_id 列，只能按 payload 里的 programId 清（压测节目固定 100000）
DELETE FROM d_order_program_sync_0 WHERE payload LIKE '%"programId":100000%';
DELETE FROM d_order_program_sync_1 WHERE payload LIKE '%"programId":100000%';
DELETE FROM d_waitlist_order_0 WHERE program_id = 100000;
DELETE FROM d_waitlist_order_1 WHERE program_id = 100000;
DELETE FROM d_waitlist_order_2 WHERE program_id = 100000;
DELETE FROM d_waitlist_order_3 WHERE program_id = 100000;
DELETE FROM d_waitlist_order_4 WHERE program_id = 100000;
DELETE FROM d_waitlist_order_5 WHERE program_id = 100000;
DELETE FROM d_waitlist_order_6 WHERE program_id = 100000;
DELETE FROM d_waitlist_order_7 WHERE program_id = 100000;

USE ticketflow_order_1;
DELETE FROM d_order_0 WHERE program_id = 100000;
DELETE FROM d_order_1 WHERE program_id = 100000;
DELETE FROM d_order_2 WHERE program_id = 100000;
DELETE FROM d_order_3 WHERE program_id = 100000;
DELETE FROM d_order_4 WHERE program_id = 100000;
DELETE FROM d_order_5 WHERE program_id = 100000;
DELETE FROM d_order_6 WHERE program_id = 100000;
DELETE FROM d_order_7 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_0 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_1 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_2 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_3 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_4 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_5 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_6 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_7 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_record_0 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_record_1 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_record_2 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_record_3 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_record_4 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_record_5 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_record_6 WHERE program_id = 100000;
DELETE FROM d_order_ticket_user_record_7 WHERE program_id = 100000;
DELETE FROM d_order_program_0 WHERE program_id = 100000;
DELETE FROM d_order_program_1 WHERE program_id = 100000;
DELETE FROM d_order_program_sync_0 WHERE payload LIKE '%"programId":100000%';
DELETE FROM d_order_program_sync_1 WHERE payload LIKE '%"programId":100000%';
DELETE FROM d_waitlist_order_0 WHERE program_id = 100000;
DELETE FROM d_waitlist_order_1 WHERE program_id = 100000;
DELETE FROM d_waitlist_order_2 WHERE program_id = 100000;
DELETE FROM d_waitlist_order_3 WHERE program_id = 100000;
DELETE FROM d_waitlist_order_4 WHERE program_id = 100000;
DELETE FROM d_waitlist_order_5 WHERE program_id = 100000;
DELETE FROM d_waitlist_order_6 WHERE program_id = 100000;
DELETE FROM d_waitlist_order_7 WHERE program_id = 100000;

SELECT 'reset done' AS status;
