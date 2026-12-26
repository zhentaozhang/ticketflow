-- =============================================================================
-- 压测后的不变量核对：正确性 > 吞吐
--
-- 用法（跑完压测、等 30 秒收敛后执行）：
--   docker exec -i ticketflow-mysql mysql -uroot -p"$MYSQL_ROOT_PASSWORD" < scripts/loadtest/sql/verify.sql
--
-- 判读标准（写进简历的那几条）：
--   1. 双卖座位数必须 = 0
--   2. 库存守恒：remain + 锁定 + 已售 = total
--   3. 卡单：sync_status 未完成 / record 未处理 应为 0 或接近 0
--   4. 落库数应 ≈ k6 报告的 biz_success（异步链路允许少量在途）
-- =============================================================================
SET NAMES utf8mb4;

-- ---------------------------------------------------------------------------
-- 1) 双卖检测：同一座位不应被两条「有效」订单占用
--    有效 = NO_PAY(1) 或 PAY(3)；CANCEL(2)/REFUND(4) 不占座
-- ---------------------------------------------------------------------------
SELECT '双卖座位数(必须为0)' AS metric, COUNT(*) AS value FROM (
    SELECT seat_id FROM ticketflow_order_0.d_order_ticket_user_0 WHERE program_id = 100000 AND order_status IN (1, 3) GROUP BY seat_id HAVING COUNT(*) > 1
    UNION ALL SELECT seat_id FROM ticketflow_order_0.d_order_ticket_user_1 WHERE program_id = 100000 AND order_status IN (1, 3) GROUP BY seat_id HAVING COUNT(*) > 1
    UNION ALL SELECT seat_id FROM ticketflow_order_0.d_order_ticket_user_2 WHERE program_id = 100000 AND order_status IN (1, 3) GROUP BY seat_id HAVING COUNT(*) > 1
    UNION ALL SELECT seat_id FROM ticketflow_order_0.d_order_ticket_user_3 WHERE program_id = 100000 AND order_status IN (1, 3) GROUP BY seat_id HAVING COUNT(*) > 1
    UNION ALL SELECT seat_id FROM ticketflow_order_0.d_order_ticket_user_4 WHERE program_id = 100000 AND order_status IN (1, 3) GROUP BY seat_id HAVING COUNT(*) > 1
    UNION ALL SELECT seat_id FROM ticketflow_order_0.d_order_ticket_user_5 WHERE program_id = 100000 AND order_status IN (1, 3) GROUP BY seat_id HAVING COUNT(*) > 1
    UNION ALL SELECT seat_id FROM ticketflow_order_0.d_order_ticket_user_6 WHERE program_id = 100000 AND order_status IN (1, 3) GROUP BY seat_id HAVING COUNT(*) > 1
    UNION ALL SELECT seat_id FROM ticketflow_order_0.d_order_ticket_user_7 WHERE program_id = 100000 AND order_status IN (1, 3) GROUP BY seat_id HAVING COUNT(*) > 1
    UNION ALL SELECT seat_id FROM ticketflow_order_1.d_order_ticket_user_0 WHERE program_id = 100000 AND order_status IN (1, 3) GROUP BY seat_id HAVING COUNT(*) > 1
    UNION ALL SELECT seat_id FROM ticketflow_order_1.d_order_ticket_user_1 WHERE program_id = 100000 AND order_status IN (1, 3) GROUP BY seat_id HAVING COUNT(*) > 1
    UNION ALL SELECT seat_id FROM ticketflow_order_1.d_order_ticket_user_2 WHERE program_id = 100000 AND order_status IN (1, 3) GROUP BY seat_id HAVING COUNT(*) > 1
    UNION ALL SELECT seat_id FROM ticketflow_order_1.d_order_ticket_user_3 WHERE program_id = 100000 AND order_status IN (1, 3) GROUP BY seat_id HAVING COUNT(*) > 1
    UNION ALL SELECT seat_id FROM ticketflow_order_1.d_order_ticket_user_4 WHERE program_id = 100000 AND order_status IN (1, 3) GROUP BY seat_id HAVING COUNT(*) > 1
    UNION ALL SELECT seat_id FROM ticketflow_order_1.d_order_ticket_user_5 WHERE program_id = 100000 AND order_status IN (1, 3) GROUP BY seat_id HAVING COUNT(*) > 1
    UNION ALL SELECT seat_id FROM ticketflow_order_1.d_order_ticket_user_6 WHERE program_id = 100000 AND order_status IN (1, 3) GROUP BY seat_id HAVING COUNT(*) > 1
    UNION ALL SELECT seat_id FROM ticketflow_order_1.d_order_ticket_user_7 WHERE program_id = 100000 AND order_status IN (1, 3) GROUP BY seat_id HAVING COUNT(*) > 1
) t;

-- ---------------------------------------------------------------------------
-- 2) 落库订单数（两个物理库 × 8 张分表求和）
--    与 k6 的 biz_success 对比：差额 = 在途/丢失
-- ---------------------------------------------------------------------------
SELECT '落库订单数' AS metric,
       (SELECT COUNT(*) FROM ticketflow_order_0.d_order_0 WHERE program_id = 100000)
     + (SELECT COUNT(*) FROM ticketflow_order_0.d_order_1 WHERE program_id = 100000)
     + (SELECT COUNT(*) FROM ticketflow_order_0.d_order_2 WHERE program_id = 100000)
     + (SELECT COUNT(*) FROM ticketflow_order_0.d_order_3 WHERE program_id = 100000)
     + (SELECT COUNT(*) FROM ticketflow_order_0.d_order_4 WHERE program_id = 100000)
     + (SELECT COUNT(*) FROM ticketflow_order_0.d_order_5 WHERE program_id = 100000)
     + (SELECT COUNT(*) FROM ticketflow_order_0.d_order_6 WHERE program_id = 100000)
     + (SELECT COUNT(*) FROM ticketflow_order_0.d_order_7 WHERE program_id = 100000)
     + (SELECT COUNT(*) FROM ticketflow_order_1.d_order_0 WHERE program_id = 100000)
     + (SELECT COUNT(*) FROM ticketflow_order_1.d_order_1 WHERE program_id = 100000)
     + (SELECT COUNT(*) FROM ticketflow_order_1.d_order_2 WHERE program_id = 100000)
     + (SELECT COUNT(*) FROM ticketflow_order_1.d_order_3 WHERE program_id = 100000)
     + (SELECT COUNT(*) FROM ticketflow_order_1.d_order_4 WHERE program_id = 100000)
     + (SELECT COUNT(*) FROM ticketflow_order_1.d_order_5 WHERE program_id = 100000)
     + (SELECT COUNT(*) FROM ticketflow_order_1.d_order_6 WHERE program_id = 100000)
     + (SELECT COUNT(*) FROM ticketflow_order_1.d_order_7 WHERE program_id = 100000) AS value;

-- ---------------------------------------------------------------------------
-- 3) 座位状态分布：未售(1) + 锁定(2) + 已售(3) = 座位总数
-- ---------------------------------------------------------------------------
SELECT '座位状态分布' AS metric, sell_status, COUNT(*) AS value
  FROM ticketflow_program_0.d_seat_0
 WHERE program_id = 100000
 GROUP BY sell_status;

-- ---------------------------------------------------------------------------
-- 4) 库存守恒：remain 应等于「未售座位数」（选座节目）
-- ---------------------------------------------------------------------------
SELECT '票档库存' AS metric, c.id, c.remain_number, c.total_number,
       (SELECT COUNT(*) FROM ticketflow_program_0.d_seat_0 s
         WHERE s.program_id = 100000 AND s.ticket_category_id = c.id AND s.sell_status = 1) AS no_sold_seats
  FROM ticketflow_program_0.d_ticket_category_0 c
 WHERE c.program_id = 100000;

-- ---------------------------------------------------------------------------
-- 5) 卡单：节目同步未完成 / 流水未处理
-- ---------------------------------------------------------------------------
SELECT '同步未完成' AS metric, COUNT(*) AS value FROM (
    SELECT id FROM ticketflow_order_0.d_order_program_sync_0 WHERE sync_status IN (1, 3)
    UNION ALL SELECT id FROM ticketflow_order_1.d_order_program_sync_1 WHERE sync_status IN (1, 3)
) t;

SELECT '流水未对账' AS metric, COUNT(*) AS value FROM (
    SELECT id FROM ticketflow_order_0.d_order_ticket_user_record_0 WHERE program_id = 100000 AND reconciliation_status = 1
    UNION ALL SELECT id FROM ticketflow_order_0.d_order_ticket_user_record_1 WHERE program_id = 100000 AND reconciliation_status = 1
    UNION ALL SELECT id FROM ticketflow_order_0.d_order_ticket_user_record_2 WHERE program_id = 100000 AND reconciliation_status = 1
    UNION ALL SELECT id FROM ticketflow_order_0.d_order_ticket_user_record_3 WHERE program_id = 100000 AND reconciliation_status = 1
    UNION ALL SELECT id FROM ticketflow_order_0.d_order_ticket_user_record_4 WHERE program_id = 100000 AND reconciliation_status = 1
    UNION ALL SELECT id FROM ticketflow_order_0.d_order_ticket_user_record_5 WHERE program_id = 100000 AND reconciliation_status = 1
    UNION ALL SELECT id FROM ticketflow_order_0.d_order_ticket_user_record_6 WHERE program_id = 100000 AND reconciliation_status = 1
    UNION ALL SELECT id FROM ticketflow_order_0.d_order_ticket_user_record_7 WHERE program_id = 100000 AND reconciliation_status = 1
    UNION ALL SELECT id FROM ticketflow_order_1.d_order_ticket_user_record_0 WHERE program_id = 100000 AND reconciliation_status = 1
    UNION ALL SELECT id FROM ticketflow_order_1.d_order_ticket_user_record_1 WHERE program_id = 100000 AND reconciliation_status = 1
    UNION ALL SELECT id FROM ticketflow_order_1.d_order_ticket_user_record_2 WHERE program_id = 100000 AND reconciliation_status = 1
    UNION ALL SELECT id FROM ticketflow_order_1.d_order_ticket_user_record_3 WHERE program_id = 100000 AND reconciliation_status = 1
    UNION ALL SELECT id FROM ticketflow_order_1.d_order_ticket_user_record_4 WHERE program_id = 100000 AND reconciliation_status = 1
    UNION ALL SELECT id FROM ticketflow_order_1.d_order_ticket_user_record_5 WHERE program_id = 100000 AND reconciliation_status = 1
    UNION ALL SELECT id FROM ticketflow_order_1.d_order_ticket_user_record_6 WHERE program_id = 100000 AND reconciliation_status = 1
    UNION ALL SELECT id FROM ticketflow_order_1.d_order_ticket_user_record_7 WHERE program_id = 100000 AND reconciliation_status = 1
) t;
