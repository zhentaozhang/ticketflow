#!/usr/bin/env bash
set -euo pipefail

# Read-only baseline/diff inspector for a single program.
# Compares d_seat.sell_status/lock_order_number with the three Redis seat zones,
# then compares d_order_ticket_user.ticket_user_id with the Redis operation flow.
#
# Required:
#   PROGRAM_ID
# Optional:
#   MYSQL_HOST/PORT/USER/PASSWORD
#   REDIS_HOST/PORT/PASSWORD/DB
#   REDIS_PREFIX (default: local)
#   CHECK_TICKET_USER (default: 1; compare d_order_ticket_user.ticket_user_id with Redis flow)
#   INCLUDE_FLOW_MISSING (default: 0; report rows whose Redis flow has already expired/archived)

PROGRAM_ID="${PROGRAM_ID:?PROGRAM_ID is required}"
if [[ ! "${PROGRAM_ID}" =~ ^[0-9]+$ ]]; then
  echo "PROGRAM_ID must be numeric" >&2
  exit 2
fi
MYSQL_HOST="${MYSQL_HOST:-127.0.0.1}"
MYSQL_PORT="${MYSQL_PORT:-3306}"
MYSQL_USER="${MYSQL_USER:-root}"
MYSQL_PASSWORD="${MYSQL_PASSWORD:-}"
REDIS_HOST="${REDIS_HOST:-127.0.0.1}"
REDIS_PORT="${REDIS_PORT:-6379}"
REDIS_PASSWORD="${REDIS_PASSWORD:-}"
REDIS_DB="${REDIS_DB:-0}"
REDIS_PREFIX="${REDIS_PREFIX:-local}"
CHECK_TICKET_USER="${CHECK_TICKET_USER:-1}"
INCLUDE_FLOW_MISSING="${INCLUDE_FLOW_MISSING:-0}"

if ! command -v mysql >/dev/null 2>&1 || ! command -v redis-cli >/dev/null 2>&1; then
  echo "mysql and redis-cli are required" >&2
  exit 2
fi

export MYSQL_PWD="${MYSQL_PASSWORD}"
mysql_args=(
  --protocol=TCP
  --host="${MYSQL_HOST}"
  --port="${MYSQL_PORT}"
  --user="${MYSQL_USER}"
  --batch --skip-column-names --raw
)

redis_args=(
  -h "${REDIS_HOST}" -p "${REDIS_PORT}" -n "${REDIS_DB}" --raw
)
if [[ -n "${REDIS_PASSWORD}" ]]; then
  redis_args+=(-a "${REDIS_PASSWORD}")
fi

sql="
SELECT program_id, ticket_category_id, id, sell_status, IFNULL(lock_order_number, '')
FROM ticketflow_program_0.d_seat_0 WHERE program_id = ${PROGRAM_ID}
UNION ALL
SELECT program_id, ticket_category_id, id, sell_status, IFNULL(lock_order_number, '')
FROM ticketflow_program_0.d_seat_1 WHERE program_id = ${PROGRAM_ID}
UNION ALL
SELECT program_id, ticket_category_id, id, sell_status, IFNULL(lock_order_number, '')
FROM ticketflow_program_1.d_seat_0 WHERE program_id = ${PROGRAM_ID}
UNION ALL
SELECT program_id, ticket_category_id, id, sell_status, IFNULL(lock_order_number, '')
FROM ticketflow_program_1.d_seat_1 WHERE program_id = ${PROGRAM_ID}
"

echo "type,seatId,dbStatus,redisState,dbOwner,redisOwner,programId,ticketCategoryId"

mysql "${mysql_args[@]}" -e "${sql}" | while IFS=$'\t' read -r program_id category_id seat_id sell_status db_owner; do
  no_sold_key="${REDIS_PREFIX}-d_mai_program_${program_id}_seat_no_sold_resolution_hash_${category_id}"
  lock_key="${REDIS_PREFIX}-d_mai_program_${program_id}_seat_lock_resolution_hash_${category_id}"
  sold_key="${REDIS_PREFIX}-d_mai_program_${program_id}_seat_sold_resolution_hash_${category_id}"
  owner_key="${REDIS_PREFIX}-d_mai_program_${program_id}_seat_lock_owner"

  in_no_sold="$(redis-cli "${redis_args[@]}" HEXISTS "${no_sold_key}" "${seat_id}")"
  in_lock="$(redis-cli "${redis_args[@]}" HEXISTS "${lock_key}" "${seat_id}")"
  in_sold="$(redis-cli "${redis_args[@]}" HEXISTS "${sold_key}" "${seat_id}")"
  redis_owner="$(redis-cli "${redis_args[@]}" HGET "${owner_key}" "${seat_id}" || true)"

  redis_state="MISSING"
  redis_zone_count=0
  if [[ "${in_no_sold}" == "1" ]]; then
    redis_state="NO_SOLD"
    redis_zone_count=$((redis_zone_count + 1))
  fi
  if [[ "${in_lock}" == "1" ]]; then
    redis_state="LOCK"
    redis_zone_count=$((redis_zone_count + 1))
  fi
  if [[ "${in_sold}" == "1" ]]; then
    redis_state="SOLD"
    redis_zone_count=$((redis_zone_count + 1))
  fi

  db_state="NO_SOLD"
  if [[ "${sell_status}" == "2" ]]; then
    db_state="LOCK"
  elif [[ "${sell_status}" == "3" ]]; then
    db_state="SOLD"
  fi

  mismatch=0
  if [[ "${db_state}" != "${redis_state}" ]]; then
    mismatch=1
  fi
  if [[ "${db_state}" == "LOCK" && -n "${db_owner}" && "${db_owner}" != "${redis_owner}" ]]; then
    mismatch=1
  fi
  if [[ "${redis_zone_count}" -gt 1 ]]; then
    mismatch=1
  fi

  if [[ "${mismatch}" == "1" ]]; then
    printf 'SEAT,%s,%s,%s,%s,%s,%s,%s\n' \
      "${seat_id}" "${db_state}" "${redis_state}" "${db_owner}" "${redis_owner}" \
      "${program_id}" "${category_id}"
  fi
done

if [[ "${CHECK_TICKET_USER}" != "1" ]]; then
  exit 0
fi
if ! command -v jq >/dev/null 2>&1; then
  echo "jq is required for d_order_ticket_user.ticket_user_id comparison; set CHECK_TICKET_USER=0 to skip" >&2
  exit 2
fi

# 订单和购票人明细按 order_number 同分片；逐物理表 UNION，避免依赖 ShardingSphere 路由。
order_sql_parts=()
for db in 0 1; do
  for shard in 0 1 2 3 4 5 6 7; do
    order_sql_parts+=(
      "SELECT o.order_number, o.identifier_id, o.user_id, u.seat_id, "
      "u.ticket_category_id, IFNULL(u.ticket_user_id, '') "
      "FROM ticketflow_order_${db}.d_order_${shard} o "
      "JOIN ticketflow_order_${db}.d_order_ticket_user_${shard} u "
      "ON u.order_number = o.order_number "
      "WHERE o.program_id = ${PROGRAM_ID}"
    )
  done
done
order_sql="$(printf '%s UNION ALL ' "${order_sql_parts[@]}")"
order_sql="${order_sql% UNION ALL }"

mysql "${mysql_args[@]}" -e "${order_sql}" |
while IFS=$'\t' read -r order_number identifier_id user_id seat_id category_id db_ticket_user; do
  if [[ -z "${identifier_id}" || "${identifier_id}" == "NULL" || -z "${user_id}" || "${user_id}" == "NULL" ]]; then
    printf 'TICKET_USER_INVALID,%s,%s,%s,%s,,%s,%s\n' \
      "${seat_id}" "${db_ticket_user}" "IDENTIFIER_OR_USER_NULL" "${order_number}" \
      "${PROGRAM_ID}" "${category_id}"
    continue
  fi

  redis_ticket_user=""
  matched_record_type=""
  for record_type in reduce changeStatus increase; do
    field="${record_type}_${identifier_id}_${user_id}"
    for record_key in \
      "${REDIS_PREFIX}-d_mai_program_record_${PROGRAM_ID}" \
      "${REDIS_PREFIX}-d_mai_program_record_finish_${PROGRAM_ID}"; do
      record_json="$(redis-cli "${redis_args[@]}" HGET "${record_key}" "${field}" || true)"
      if [[ -z "${record_json}" ]]; then
        continue
      fi
      candidate="$(
        printf '%s' "${record_json}" |
          jq -r --arg seat "${seat_id}" --arg category "${category_id}" '
            [ .ticketCategoryRecordList[]?
              | select((.ticketCategoryId | tostring) == $category)
              | .seatRecordList[]?
              | select((.seatId | tostring) == $seat)
              | select(.ticketUserId != null)
              | (.ticketUserId | tostring)
            ][0] // empty' 2>/dev/null || true
      )"
      if [[ -n "${candidate}" ]]; then
        redis_ticket_user="${candidate}"
        matched_record_type="${record_type}"
        break 2
      fi
    done
  done

  if [[ -z "${redis_ticket_user}" ]]; then
    if [[ "${INCLUDE_FLOW_MISSING}" == "1" ]]; then
      printf 'TICKET_USER_NO_FLOW,%s,%s,%s,%s,,%s,%s\n' \
        "${seat_id}" "${db_ticket_user}" "MISSING" "${order_number}" \
        "${PROGRAM_ID}" "${category_id}"
    fi
  elif [[ "${db_ticket_user}" != "${redis_ticket_user}" ]]; then
    printf 'TICKET_USER,%s,%s,%s,%s,%s,%s,%s\n' \
      "${seat_id}" "${db_ticket_user}" "${redis_ticket_user}" "${order_number}" \
      "${matched_record_type}" "${PROGRAM_ID}" "${category_id}"
  fi
done
