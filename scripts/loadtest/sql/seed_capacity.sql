-- =============================================================================
-- 压测容量种子：把 program 100000 的座位池扩到 26 万（k6 索引空间），票档库存提到 30 万
--
-- 为什么需要它：
--   压测节目默认只有 20,100 个座位（票档 100001=100、100002=20,000）。
--   而「不选座下单」走的是自动匹配座位（ProgramOrderCacheService#matchAdjacentSeatsInRowMap），
--   同样会真实占用座位 —— 所以 1000 rps 跑 20 秒就会把座位耗尽，
--   之后全是 SEAT_OCCUPY，测到的是座位数而不是系统吞吐。
--
-- 幂等：可重复执行。座位 id 从 1000230001 起（已存在的是 1000020001..1000220000）。
-- 执行：docker exec -i ticketflow-mysql mysql -uroot -p"$MYSQL_ROOT_PASSWORD" < scripts/loadtest/sql/seed_capacity.sql
-- =============================================================================
SET NAMES utf8mb4;
-- 递归 CTE 默认上限 1000，插 20 万行必须抬高
SET SESSION cte_max_recursion_depth = 300000;

USE ticketflow_program_0;

-- 1) 票档库存提到 30 万（座位 28 万 + 余量），避免库存先于座位成为上限
UPDATE d_ticket_category_0
   SET total_number = 300000, remain_number = 300000
 WHERE id = 100002 AND program_id = 100000;

-- 2) 追加 20 万座位：id 1000230001..1002230000
--    行/列由序号推导（每行 100 座），与 k6 侧 lib/common.js 的 seatOf() 保持同一映射
INSERT INTO d_seat_0 (id, program_id, ticket_category_id, row_code, col_code,
                      seat_type, price, sell_status, create_time, edit_time, status)
WITH RECURSIVE seq(n) AS (
    SELECT 1
    UNION ALL
    SELECT n + 1 FROM seq WHERE n < 200000
)
SELECT 1000230000 + n,
       100000,
       100002,
       FLOOR((n - 1) / 100) + 1,
       MOD(n - 1, 100) + 1,
       1,
       100.00,
       1,
       NOW(), NOW(), 1
  FROM seq
    ON DUPLICATE KEY UPDATE sell_status = 1;

SELECT COUNT(*) AS seats_after_seed FROM d_seat_0 WHERE program_id = 100000;

-- 3) 追加第二批 6 万座位：id 1000430001..1000490000（行 2001..2600）
--    用途：400 rps × 10 分钟需要 24 万单，只有 20 万座会在第 8 分钟耗尽。
--    仍然是每行 100 座，与 lib/common.js 的 seatOf() 同一映射。
INSERT INTO d_seat_0 (id, program_id, ticket_category_id, row_code, col_code,
                      seat_type, price, sell_status, create_time, edit_time, status)
WITH RECURSIVE seq(n) AS (
    SELECT 200001
    UNION ALL
    SELECT n + 1 FROM seq WHERE n < 260000
)
SELECT 1000230000 + n,
       100000,
       100002,
       FLOOR((n - 1) / 100) + 1,
       MOD(n - 1, 100) + 1,
       1,
       100.00,
       1,
       NOW(),
       NOW(),
       1
FROM seq
ON DUPLICATE KEY UPDATE sell_status = 1;
