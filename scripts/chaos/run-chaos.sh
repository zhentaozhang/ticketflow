#!/usr/bin/env bash
# =============================================================================
# 5 分钟混沌故障注入剧本（配合 docker/docker-compose.chaos.yml）
# 前提：业务容器已通过 toxiproxy 连接 mysql / redis / kafka（或在 compose 中覆盖地址）
# 用法：bash scripts/chaos/run-chaos.sh
# =============================================================================
set -euo pipefail
cd "$(dirname "$0")/../.."

TOXI="${TOXI_URL:-http://127.0.0.1:8474}"
DURATION="${DURATION:-5m}"
VUS="${VUS:-50}"
RESULT_DIR="loadtest/results/chaos-$(date +%Y%m%d-%H%M%S)"
mkdir -p "$RESULT_DIR"

inject() {
  local proxy="$1" toxic="$2"
  curl -sS -X POST "$TOXI/proxies/$proxy/toxics" -H 'Content-Type: application/json' -d "$toxic" >/dev/null || true
}

echo "== [chaos] T+00s 启动混合负载 =="
k6 run --vus "$VUS" --duration "$DURATION" \
  -e BASE_URL="${BASE_URL:-http://127.0.0.1:6085}" \
  -e TOKEN="${TOKEN:-}" \
  scripts/chaos/workload-mixed.js > "$RESULT_DIR/workload.log" 2>&1 &
K6_PID=$!

sleep 45
echo "== [chaos] T+45s kafka 1500ms 延迟 20s =="
inject kafka '{"name":"latency_kafka","type":"latency","attributes":{"latency":1500},"stream":"downstream"}'
sleep 20
curl -sS -X DELETE "$TOXI/proxies/kafka/toxics/latency_kafka" >/dev/null || true

sleep 45
echo "== [chaos] T+110s mysql 800ms 抖动 + 连接重置 20s =="
inject mysql '{"name":"latency_mysql","type":"latency","attributes":{"latency":800},"stream":"downstream"}'
inject mysql '{"name":"reset_mysql","type":"reset_peer","attributes":{"timeout":5000},"toxicity":0.05}'
sleep 20
curl -sS -X DELETE "$TOXI/proxies/mysql/toxics/latency_mysql" >/dev/null || true
curl -sS -X DELETE "$TOXI/proxies/mysql/toxics/reset_mysql" >/dev/null || true

sleep 50
echo "== [chaos] T+180s 重启 program 容器 =="
if command -v docker >/dev/null 2>&1; then
  docker compose -f docker/docker-compose.yml restart program >/dev/null 2>&1 || true
fi

sleep 50
echo "== [chaos] T+230s 等待负载结束并检查守恒 =="
sleep 70
wait "$K6_PID" || true

if [ -f tools/tfctl/tfctl.py ]; then
  python3 tools/tfctl/tfctl.py invariants --program-id "${PROGRAM_ID:-100000}" \
    > "$RESULT_DIR/invariants.txt" 2>&1 || true
fi
echo "== [chaos] 结果输出至 $RESULT_DIR =="
