-- =============================================================================
-- 压测节目基础数据：program_id=100000，票档 id=100002
-- 与 seed_capacity.sql 的 26 万座位、lib/common.js 的 PROGRAM_ID/CATEGORY_ID 对齐。
-- 幂等：可反复执行；只写 ticketflow_program_0 的 ds_0/table_0（基因路由与 100000 一致）。
-- =============================================================================
SET NAMES utf8mb4;
USE ticketflow_program_0;

INSERT INTO d_program_0 (
  id, program_group_id, area_id, program_category_id, parent_program_category_id,
  title, detail, per_order_limit_purchase_count, per_account_limit_purchase_count,
  permit_choose_seat, create_time, edit_time, status
) VALUES (
  100000, 100000, 2, 1, 1,
  '压测演出', '压测占位节目', 10, 0,
  1, NOW(), NOW(), 1
)
ON DUPLICATE KEY UPDATE
  title = VALUES(title), detail = VALUES(detail),
  per_order_limit_purchase_count = VALUES(per_order_limit_purchase_count),
  per_account_limit_purchase_count = VALUES(per_account_limit_purchase_count),
  permit_choose_seat = VALUES(permit_choose_seat), status = 1;

INSERT INTO d_program_group_0 (
  id, program_json, recent_show_time, create_time, edit_time, status
) VALUES (
  100000, '[{"programId":100000,"areaId":2,"areaIdName":"北京"}]',
  '2027-08-20 19:00:00', NOW(), NOW(), 1
)
ON DUPLICATE KEY UPDATE
  program_json = VALUES(program_json), recent_show_time = VALUES(recent_show_time), status = 1;

INSERT INTO d_program_show_time_0 (
  id, program_id, show_time, show_day_time, show_week_time, area_id, create_time, edit_time, status
) VALUES (
  100000, 100000, '2027-08-20 19:00:00', '2027-08-20 00:00:00', '周五', 2, NOW(), NOW(), 1
)
ON DUPLICATE KEY UPDATE
  show_time = VALUES(show_time), show_day_time = VALUES(show_day_time), status = 1;

INSERT INTO d_ticket_category_0 (
  id, program_id, introduce, price, total_number, remain_number, create_time, edit_time, status
) VALUES (
  100002, 100000, '压测票档', 100.00, 300000, 300000, NOW(), NOW(), 1
)
ON DUPLICATE KEY UPDATE
  price = VALUES(price), total_number = VALUES(total_number), remain_number = VALUES(remain_number), status = 1;
