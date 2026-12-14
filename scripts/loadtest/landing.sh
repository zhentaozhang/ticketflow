#!/usr/bin/env bash
# =============================================================================
# 端到端落库率探针
#
#   scripts/loadtest/landing.sh <rate> <duration>
#
# 为什么需要它：HTTP 200 只代表「受理」，订单真正落库是异步的。
# 压测发现 250rps 持续时受理 11.7 万、落库仅 2.6 万（22.4%）——
# 差别全在消费端的丢弃闸（默认 20s）里。这个脚本直接量「落地率」。
#
# 输出：受理数(k6) / 落库增量(MySQL) / 落地率 / Kafka lag
# =============================================================================
set -euo pipefail
cd "$(dirname "$0")/../.."

RATE="${1:?用法: landing.sh <rate> <duration>}"
DUR="${2:-90s}"
SETTLE="${SETTLE:-20}"                 # 跑完等多少秒让队列收敛
OUT_DIR="${OUT_DIR:-loadtest/results/landing}"
ENV_FILE="${ENV_FILE:-docker/.env}"

MYSQL_PWD_="$(grep -E '^MYSQL_ROOT_PASSWORD=' "$ENV_FILE" | cut -d= -f2-)"
mkdir -p "$OUT_DIR"

count_orders() {
  docker exec -i ticketflow-mysql mysql -uroot -p"$MYSQL_PWD_" -N -e "
  SELECT (SELECT COUNT(*) FROM ticketflow_order_0.d_order_0 WHERE program_id=100000)
       + (SELECT COUNT(*) FROM ticketflow_order_0.d_order_1 WHERE program_id=100000)
       + (SELECT COUNT(*) FROM ticketflow_order_0.d_order_2 WHERE program_id=100000)
       + (SELECT COUNT(*) FROM ticketflow_order_0.d_order_3 WHERE program_id=100000)
       + (SELECT COUNT(*) FROM ticketflow_order_0.d_order_4 WHERE program_id=100000)
       + (SELECT COUNT(*) FROM ticketflow_order_0.d_order_5 WHERE program_id=100000)
       + (SELECT COUNT(*) FROM ticketflow_order_0.d_order_6 WHERE program_id=100000)
       + (SELECT COUNT(*) FROM ticketflow_order_0.d_order_7 WHERE program_id=100000)
       + (SELECT COUNT(*) FROM ticketflow_order_1.d_order_0 WHERE program_id=100000)
       + (SELECT COUNT(*) FROM ticketflow_order_1.d_order_1 WHERE program_id=100000)
       + (SELECT COUNT(*) FROM ticketflow_order_1.d_order_2 WHERE program_id=100000)
       + (SELECT COUNT(*) FROM ticketflow_order_1.d_order_3 WHERE program_id=100000)
       + (SELECT COUNT(*) FROM ticketflow_order_1.d_order_4 WHERE program_id=100000)
       + (SELECT COUNT(*) FROM ticketflow_order_1.d_order_5 WHERE program_id=100000)
       + (SELECT COUNT(*) FROM ticketflow_order_1.d_order_6 WHERE program_id=100000)
       + (SELECT COUNT(*) FROM ticketflow_order_1.d_order_7 WHERE program_id=100000);" 2>/dev/null
}

lag() {
  python3 tools/tfctl/tfctl.py lag 2>/dev/null | grep -oE "total_lag=[0-9]+" | cut -d= -f2 || echo 0
}

before=$(count_orders)
echo ">> 起始落库: $before ; 目标 ${RATE} rps / ${DUR}"

SUMMARY="$OUT_DIR/landing-${RATE}-$(date +%H%M%S).json"
# 默认座位区间必须同时满足两点：① 按 rate × 时长预留够座位；② 不越过 k6 的索引空间
# （SEAT_TOTAL=26 万）。400 rps × 10m 需要 24 万座，原来的固定公式会算出越界区间。
DUR_SEC=$(python3 - "$DUR" <<'PYEOF'
import re, sys
m = re.fullmatch(r'(\d+)([smh])', sys.argv[1].strip())
print(int(m.group(1)) * {'s': 1, 'm': 60, 'h': 3600}[m.group(2)] if m else 600)
PYEOF
)
NEED=$(( RATE * DUR_SEC ))
DEFAULT_OFFSET=$(( 10000 + (RATE * 700) % 150000 ))
if [ $(( DEFAULT_OFFSET + NEED )) -gt 255000 ]; then DEFAULT_OFFSET=10000; fi
SEAT_OFFSET="${SEAT_OFFSET:-$DEFAULT_OFFSET}"

k6 run -e RATE="$RATE" -e DUR="$DUR" -e SEAT_OFFSET="$SEAT_OFFSET" \
  --summary-export "$SUMMARY" scripts/loadtest/capacity.js > "$OUT_DIR/landing-${RATE}.log" 2>&1 || true

accepted=$(python3 -c 'import json,sys
d=json.load(open(sys.argv[1]))
print(d.get("metrics",{}).get("biz_success",{}).get("passes",0))' "$SUMMARY")

lag_mid=$(lag)
echo ">> 受理 ${accepted}，等待 ${SETTLE}s 收敛..."
sleep "$SETTLE"
after=$(count_orders)
lag_end=$(lag)
landed=$(( after - before ))

echo ""
echo "| 目标 rps | 受理 | 落库 | 落地率 | lag 峰值 |"
echo "|---:|---:|---:|---:|---:|"
if [ "$accepted" -gt 0 ]; then
  ratio=$(python3 -c "print(f'{$landed/$accepted*100:.2f}%')")
else
  ratio="-"
fi
echo "| $RATE | $accepted | $landed | $ratio | $lag_mid |"
echo ">> lag 收敛后: $lag_end"
