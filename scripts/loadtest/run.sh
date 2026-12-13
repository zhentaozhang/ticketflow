#!/usr/bin/env bash
# =============================================================================
# 压测驱动：重置数据 → 跑场景 → 校验不变量 → 归档结果
#
# 用法：
#   scripts/loadtest/run.sh seed                    # 一次性：把座位池扩到 22 万
#   scripts/loadtest/run.sh reset                   # 每轮前：恢复可售状态、清订单
#   scripts/loadtest/run.sh verify                  # 跑完：超卖/丢单/守恒核对
#   scripts/loadtest/run.sh calibrate 2000 30s      # 压测机自身上限标定
#   scripts/loadtest/run.sh read 50 3m              # 只读基线
#   scripts/loadtest/run.sh order 300 10m           # 稳态（90% 读 / 10% 下单）
#   scripts/loadtest/run.sh capacity 500 60s        # 容量单档
#   scripts/loadtest/run.sh pulse 3000              # 突刺
#   scripts/loadtest/run.sh sweep "100 250 500" 30s # 阶梯：每档前自动 reset
#
# 结果归档在 loadtest/results/<时间戳>/（该目录被 gitignore）
# =============================================================================
set -euo pipefail
cd "$(dirname "$0")/../.."   # 仓库根

MYSQL_CONTAINER="${MYSQL_CONTAINER:-ticketflow-mysql}"
ENV_FILE="${ENV_FILE:-docker/.env}"
STAMP="$(date +%Y%m%d-%H%M%S)"
OUT_DIR="${OUT_DIR:-loadtest/results/$STAMP}"

die() { echo "[loadtest][FAIL] $*" >&2; exit 1; }

mysql_pwd() {
  [ -f "$ENV_FILE" ] || die "缺少 $ENV_FILE（先执行 scripts/gen-env.sh）"
  grep -E '^MYSQL_ROOT_PASSWORD=' "$ENV_FILE" | cut -d= -f2-
}

redis_pwd() {
  grep -E '^REDIS_PASSWORD=' "$ENV_FILE" | cut -d= -f2-
}

# 清掉压测节目的全部 Redis 缓存（节目详情、座位三区、库存、账号计数）。
# 只清 DB 不够：座位锁定/已售状态在 Redis 里，不清就会继承上一轮的残留，
# 下一轮第一单就报「座位已锁定」。
redis_clean() {
  local pwd
  pwd="$(redis_pwd)"
  docker exec ticketflow-redis redis-cli -a "$pwd" --no-auth-warning --scan --pattern '*100000*' 2>/dev/null \
    | xargs -r -n 50 docker exec -i ticketflow-redis redis-cli -a "$pwd" --no-auth-warning del >/dev/null 2>&1 || true
}

sql_file() {
  local f="$1"
  [ -f "$f" ] || die "缺少 SQL 文件: $f"
  docker exec -i "$MYSQL_CONTAINER" mysql -uroot -p"$(mysql_pwd)" < "$f"
}

ensure_k6() { command -v k6 >/dev/null || die "未安装 k6（brew install k6）"; }

# 预热节目缓存：反复打 detail + 座位图，直到 Redis 未售区建满。
# 为什么要循环重试：program 刚重启时 StartupTask（布隆过滤器）可能还没跑完，
# 此时 detail 会返回 PROGRAM_NOT_FOUND，只打一次就永远等不到座位区。
warmup() {
  local pwd B cap cid tok n prev try
  pwd="$(redis_pwd)"
  B="${BASE_URL:-http://localhost:6085}"
  cap=$(curl -s -X POST "$B/ticketflow/user/user/captcha/check/need" -H 'Content-Type: application/json' -d '{}')
  cid=$(printf '%s' "$cap" | python3 -c 'import sys,json;print(json.load(sys.stdin)["data"]["captchaId"])' 2>/dev/null)
  tok=$(curl -s -X POST "$B/ticketflow/user/user/login" -H 'Content-Type: application/json' \
        -d "{\"mobile\":\"19900000000\",\"password\":\"Loadtest123!\",\"code\":\"0001\",\"captchaId\":\"$cid\"}" 2>/dev/null \
        | python3 -c 'import sys,json;print(json.load(sys.stdin)["data"]["token"])' 2>/dev/null)
  [ -n "$tok" ] || { echo "[warmup][warn] 登录失败，跳过预热"; return 1; }

  local expect="${EXPECTED_SEATS:-220000}"
  prev=-1
  for try in $(seq 1 90); do
    # 每 3 秒重打一次，触发缓存重建（detail 失败就继续试）
    if [ $((try % 3)) -eq 1 ]; then
      curl -s -o /dev/null -X POST "$B/ticketflow/program/program/detail" \
        -H 'Content-Type: application/json' -H "token: $tok" -d '{"id":100000}'
      curl -s -o /dev/null -X POST "$B/ticketflow/program/seat/relate/info" \
        -H 'Content-Type: application/json' -H "token: $tok" \
        -d '{"programId":100000,"ticketCategoryId":100002}'
    fi
    n=$(docker exec ticketflow-redis redis-cli -a "$pwd" --no-auth-warning \
        hlen 'ticketflow-d_mai_program_{100000}_seat_no_sold_resolution_hash_100002' 2>/dev/null)
    n=${n:-0}
    if [ "$n" = "$expect" ] && [ "$n" = "$prev" ]; then
      echo ">> 缓存就绪，未售区 $n"
      return 0
    fi
    prev="$n"
    sleep 1
  done
  echo "[warmup][warn] 缓存预热超时（期望 ${expect}，实际 ${prev}）"
  return 1
}

# 重启 program：清 Redis 后它的 Caffeine 本地缓存仍持有 ProgramVo，
# 于是 detail 直接命中本地缓存、不会再重建 Redis 座位区，导致状态不一致。
restart_program() {
  docker compose -f docker/docker-compose.yml restart program >/dev/null 2>&1 || true
  local h=""
  for _ in $(seq 1 40); do
    h=$(docker inspect --format '{{.State.Health.Status}}' docker-program-1 2>/dev/null)
    [ "$h" = "healthy" ] && { echo ">> program 已重启"; return 0; }
    sleep 2
  done
  echo "[warn] program 重启后未就绪（health=${h}）"
}

# 每个场景跑完都自动核对一次，避免"跑得很快但超卖了"
verify_and_save() {
  mkdir -p "$OUT_DIR"
  sql_file scripts/loadtest/sql/verify.sql | tee "$OUT_DIR/verify-$1.txt"
}

cmd="${1:-help}"
shift || true

case "$cmd" in
  seed)
    ensure_k6
    echo ">> 扩容座位池（22 万）与票档库存（30 万）..."
    sql_file scripts/loadtest/sql/seed_capacity.sql
    ;;

  reset)
    echo ">> 重置 program 100000 的库存/座位/订单..."
    sql_file scripts/loadtest/sql/reset.sql
    echo ">> 清理该节目的 Redis 缓存（座位三区/库存/详情）..."
    redis_clean
    restart_program
    warmup || exit 1
    ;;

  verify)
    sql_file scripts/loadtest/sql/verify.sql
    ;;

  calibrate)
    ensure_k6
    rate="${1:-2000}"; dur="${2:-30s}"
    mkdir -p "$OUT_DIR"
    echo ">> 压测机标定 rate=${rate}/s dur=${dur}（打网关健康检查）"
    k6 run -e RATE="$rate" -e DUR="$dur" \
      --summary-export "$OUT_DIR/calibrate-${rate}.json" \
      scripts/loadtest/calibrate.js
    ;;

  read)
    ensure_k6
    vus="${1:-50}"; dur="${2:-3m}"
    mkdir -p "$OUT_DIR"
    k6 run -e VUS="$vus" -e DUR="$dur" \
      --summary-export "$OUT_DIR/read-${vus}.json" \
      scripts/loadtest/read.js
    verify_and_save "read-${vus}"
    ;;

  order)
    ensure_k6
    rate="${1:-300}"; dur="${2:-10m}"
    mkdir -p "$OUT_DIR"
    k6 run -e RATE="$rate" -e DUR="$dur" \
      --summary-export "$OUT_DIR/order-${rate}.json" \
      scripts/loadtest/order.js
    verify_and_save "order-${rate}"
    ;;

  capacity)
    ensure_k6
    rate="${1:-500}"; dur="${2:-60s}"
    mkdir -p "$OUT_DIR"
    echo ">> 容量单档 rate=${rate}/s dur=${dur}"
    k6 run -e RATE="$rate" -e DUR="$dur" \
      --summary-export "$OUT_DIR/capacity-${rate}.json" \
      scripts/loadtest/capacity.js
    verify_and_save "capacity-${rate}"
    ;;

  sweep)
    ensure_k6
    rates="${1:?用法: sweep \"100 250 500\" 30s}"
    dur="${2:-30s}"
    mkdir -p "$OUT_DIR"
    for r in $rates; do
      echo ""
      echo "==================== 档位 ${r} rps / ${dur} ===================="
      sql_file scripts/loadtest/sql/reset.sql >/dev/null
      redis_clean
      restart_program
      warmup || { echo "[warn] 档位 $r 预热失败，跳过"; continue; }
      # JIT/连接池预热：重启后的 JVM 是冷的，直接上量会把「冷启动」测成「系统上限」。
      # 先跑 10s × 50rps（约 500 单，对座位/库存可忽略），再跑测量档。
      sleep 3
      k6 run -e RATE=50 -e DUR=10s -e SEAT_OFFSET=0 scripts/loadtest/capacity.js >/dev/null 2>&1 || true
      k6 run -e RATE="$r" -e DUR="$dur" -e SEAT_OFFSET=10000 \
        --summary-export "$OUT_DIR/capacity-${r}.json" \
        scripts/loadtest/capacity.js || true   # 阈值未达标也要继续下一档
      verify_and_save "capacity-${r}"
    done
    echo ""
    echo ">> 汇总（每档的 summary 在 $OUT_DIR）"
    ;;

  pulse)
    ensure_k6
    vus="${1:-3000}"
    mkdir -p "$OUT_DIR"
    echo ">> 突刺 VUS=${vus}"
    k6 run -e VUS="$vus" \
      --summary-export "$OUT_DIR/pulse-${vus}.json" \
      scripts/loadtest/pulse.js
    verify_and_save "pulse-${vus}"
    ;;

  *)
    sed -n '2,20p' "$0"
    exit 0
    ;;
esac

echo ""
echo ">> 结果目录: $OUT_DIR"
