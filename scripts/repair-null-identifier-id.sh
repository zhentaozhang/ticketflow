#!/usr/bin/env bash
#
# 修复历史订单里 identifier_id IS NULL 的脏数据（T0-1b）。
#
# 背景：V1/早期链路曾在缺少记录标识时仍写入订单，导致 Redis 流水键变成
# reduce_null_<userId>。对账任务解析该键会抛 NumberFormatException，整轮对账被打挂；
# 这些订单也永远不会被自动标记为已对账。
#
# 修复口径（只加状态、不删数据，可重复执行）：
#   1. d_order             reconciliation_status = 2
#   2. d_order_ticket_user reconciliation_status = 2
#   3. d_order_ticket_user_record reconciliation_status = 2
#   4. d_order_program     handle_status = 2
#
# 用法：
#   ./scripts/repair-null-identifier-id.sh            # 默认 dry-run，只统计
#   DRY_RUN=0 ./scripts/repair-null-identifier-id.sh  # 真正执行
#
# 环境变量：MYSQL_HOST / MYSQL_PORT / MYSQL_USER / MYSQL_PASSWORD
#           ORDER_DB_PREFIX（默认 ticketflow_order_）
#
set -euo pipefail

MYSQL_HOST="${MYSQL_HOST:-127.0.0.1}"
MYSQL_PORT="${MYSQL_PORT:-3306}"
MYSQL_USER="${MYSQL_USER:-root}"
MYSQL_PASSWORD="${MYSQL_PASSWORD:-root}"
ORDER_DB_PREFIX="${ORDER_DB_PREFIX:-ticketflow_order_}"
DRY_RUN="${DRY_RUN:-1}"

ORDER_SHARDS=(0 1 2 3 4 5 6 7)
PROGRAM_SHARDS=(0 1)

mysql_exec() {
  local db="$1"
  MYSQL_PWD="${MYSQL_PASSWORD}" mysql \
    --host="${MYSQL_HOST}" --port="${MYSQL_PORT}" --user="${MYSQL_USER}" \
    --database="${db}" --batch --raw --skip-column-names
}

echo "== 修复 identifier_id IS NULL 订单 =="
echo "host=${MYSQL_HOST}:${MYSQL_PORT} db_prefix=${ORDER_DB_PREFIX} dry_run=${DRY_RUN}"

for db_index in 0 1; do
  db="${ORDER_DB_PREFIX}${db_index}"
  echo "-- database: ${db}"

  sql=""
  for shard in "${ORDER_SHARDS[@]}"; do
    sql+="
CREATE TEMPORARY TABLE tmp_null_${shard} (order_number BIGINT PRIMARY KEY);
INSERT INTO tmp_null_${shard}
  SELECT order_number FROM d_order_${shard} WHERE identifier_id IS NULL;
SELECT 'd_order_${shard}' AS table_name, COUNT(*) AS rows_to_fix FROM tmp_null_${shard};
"
    if [[ "${DRY_RUN}" != "1" ]]; then
      sql+="
UPDATE d_order_${shard} d JOIN tmp_null_${shard} t ON d.order_number = t.order_number
  SET d.reconciliation_status = 2
  WHERE d.reconciliation_status <> 2;
UPDATE d_order_ticket_user_${shard} u JOIN tmp_null_${shard} t ON u.order_number = t.order_number
  SET u.reconciliation_status = 2
  WHERE u.reconciliation_status <> 2;
UPDATE d_order_ticket_user_record_${shard} r JOIN tmp_null_${shard} t ON r.order_number = t.order_number
  SET r.reconciliation_status = 2
  WHERE r.reconciliation_status <> 2;
"
    fi
    sql+="DROP TEMPORARY TABLE tmp_null_${shard};
"
  done

  if [[ "${DRY_RUN}" != "1" ]]; then
    for shard in "${PROGRAM_SHARDS[@]}"; do
      sql+="
UPDATE d_order_program_${shard} p
  JOIN (
    SELECT order_number FROM d_order_0 WHERE identifier_id IS NULL
    UNION
    SELECT order_number FROM d_order_1 WHERE identifier_id IS NULL
    UNION
    SELECT order_number FROM d_order_2 WHERE identifier_id IS NULL
    UNION
    SELECT order_number FROM d_order_3 WHERE identifier_id IS NULL
    UNION
    SELECT order_number FROM d_order_4 WHERE identifier_id IS NULL
    UNION
    SELECT order_number FROM d_order_5 WHERE identifier_id IS NULL
    UNION
    SELECT order_number FROM d_order_6 WHERE identifier_id IS NULL
    UNION
    SELECT order_number FROM d_order_7 WHERE identifier_id IS NULL
  ) t ON p.order_number = t.order_number
  SET p.handle_status = 2
  WHERE p.handle_status <> 2;
"
    done
  fi

  echo "${sql}" | mysql_exec "${db}"
done

echo "== 完成。dry-run 只输出统计；DRY_RUN=0 时才真正更新。 =="
