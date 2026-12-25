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

# 清掉压测节目的全部 Redis 缓存（节目详情、座位位图、库存、账号计数）。
# 只清 DB 不够：座位锁定/已售状态在 Redis 里，不清就会继承上一轮的残留，
# 下一轮第一单就报「座位已锁定」。
redis_clean() {
  local pwd
  pwd="$(redis_pwd)"
  # 两类键必须都清：
  #   1) 压测节目相关（节目详情/座位位图/库存/限购计数）——键名里带 programId
  #   2) 下单幂等键 ticketflow-d_mai_order_request_{观演人id}_... —— 键名里【不带】programId，
  #      只按 *100000* 清会留下每单一个键，上一轮 10 分钟就能堆近百万个，
  #      最终把 Redis 顶到 maxmemory（noeviction）→ 之后所有座位锁写入直接报错。
  docker exec ticketflow-redis redis-cli -a "$pwd" --no-auth-warning EVAL \
    "local ks=redis.call('keys','*100000*'); for i=1,#ks do redis.call('del',ks[i]) end; return #ks" 0 2>/dev/null || true
  docker exec ticketflow-redis redis-cli -a "$pwd" --no-auth-warning EVAL \
    "local ks=redis.call('keys','ticketflow-d_mai_order_request_*'); for i=1,#ks do redis.call('del',ks[i]) end; return #ks" 0 2>/dev/null || true
  # 清理后必须确认没有顶到上限，否则这一轮的所有数据都不可信
  local used limit
  used=$(docker exec ticketflow-redis redis-cli -a "$pwd" --no-auth-warning INFO memory 2>/dev/null | tr -d '\r' | awk -F: '/^used_memory:/{print $2}')
  limit=$(docker exec ticketflow-redis redis-cli -a "$pwd" --no-auth-warning INFO memory 2>/dev/null | tr -d '\r' | awk -F: '/^maxmemory:/{print $2}')
  if [ -n "$used" ] && [ -n "$limit" ] && [ "$limit" -gt 0 ]; then
    echo "[reset] Redis 清理后 used=$((used/1024/1024))MB / max=$((limit/1024/1024))MB"
    [ "$used" -gt $((limit * 8 / 10)) ] && echo "[reset][warn] Redis 已用超过 80%，存在写被拒（noeviction）风险"
  fi
}

sql_file() {
  local f="$1"
  [ -f "$f" ] || die "缺少 SQL 文件: $f"
  docker exec -i "$MYSQL_CONTAINER" mysql -uroot -p"$(mysql_pwd)" < "$f"
}

ensure_k6() { command -v k6 >/dev/null || die "未安装 k6（brew install k6）"; }

# 预热节目缓存：反复打 detail + 座位图，直到 Redis 座位位图建满。
# 为什么要循环重试：program 刚重启时 StartupTask（布隆过滤器）可能还没跑完，
# 此时 detail 会返回 PROGRAM_NOT_FOUND，只打一次就永远等不到座位缓存。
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

  local expect="${EXPECTED_SEATS:-280000}"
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
      # 网关的渠道数据缓存必须预热：RequestValidationFilter 每个请求都要读
      # ticketflow-channel_data_0001，缺失时会走 SingleFlight + Feign 回源，
      # 高并发下整个网关被串行化（实测 250 rps 掉到 ~80 qps、请求挂到 60s 超时）。
      local ck="ticketflow-channel_data_0001"
      local has
      has=$(docker exec ticketflow-redis redis-cli -a "$pwd" --no-auth-warning EXISTS "$ck" 2>/dev/null)
      if [ "${has:-0}" = "0" ]; then
        curl -s -o /dev/null -X POST "$B/ticketflow/program/program/detail" \
          -H 'Content-Type: application/json' -H "token: $tok" -d '{"id":100000}'
        has=$(docker exec ticketflow-redis redis-cli -a "$pwd" --no-auth-warning EXISTS "$ck" 2>/dev/null)
      fi
      # 用户服务回填渠道数据用的是 5 分钟 TTL（为密钥轮换），而网关每个请求都要读这个 key：
      # 10 分钟压测必然跨过一次过期，过期瞬间网关靠 SingleFlight + Feign 回源，
      # 高并发下会被串行化（实测请求挂到 60s、受理掉到 31%）。
      # 压测期把它延到 1 小时，只影响本轮测试，不改生产 TTL。
      if [ "${has:-0}" = "1" ]; then
        docker exec ticketflow-redis redis-cli -a "$pwd" --no-auth-warning EXPIRE "$ck" 3600 >/dev/null 2>&1
      fi
      echo ">> 缓存就绪，未售区 $n（网关渠道缓存 channel_data=${has:-0}，TTL 已延到 1h）"
      [ "${has:-0}" = "0" ] && echo "[warmup][warn] 渠道数据缓存仍为空，本轮网关会串行化回源"
      return 0
    fi
    prev="$n"
    sleep 1
  done
  echo "[warmup][warn] 缓存预热超时（期望 ${expect}，实际 ${prev}）"
  return 1
}

# 重启 program：清 Redis 后它的 Caffeine 本地缓存仍持有 ProgramVo，
# 于是 detail 直接命中本地缓存、不会再重建 Redis 座位缓存，导致状态不一致。
# 清空 create_order 的消费积压：轮与轮之间必须从"空队列"开始。
# reset 必须同时清 Kafka 积压，只清 DB/Redis 不够：上一轮没消化的消息会继续被消费（且绝大多数已超过丢弃闸），
# 新一轮的消费端 CPU 全耗在回滚上一轮上——实测让 300 rps 的落地率掉到 6%。
kafka_purge() {
  local group="createOrderKafkaListener"
  local k=/opt/bitnami/kafka/bin
  local topic
  topic=$(docker exec ticketflow-kafka "$k/kafka-topics.sh" --bootstrap-server 127.0.0.1:9092 --list 2>/dev/null \
    | grep -m1 'create_order')
  [ -n "$topic" ] || { echo "[reset][warn] 找不到 create_order topic，跳过积压清理"; return 0; }
  local lag
  lag=$(docker exec ticketflow-kafka "$k/kafka-consumer-groups.sh" --bootstrap-server 127.0.0.1:9092 \
    --describe --group "$group" 2>/dev/null \
    | awk 'NR>1 && $6 ~ /^[0-9]+$/ {s+=$6} END {print s+0}')
  echo ">> Kafka 积压清理前 lag=${lag:-0}"
  [ "${lag:-0}" -eq 0 ] && return 0
  # 消费组必须 inactive 才能改位点：先停 order 容器
  docker stop docker-order-1 >/dev/null 2>&1
  # 组必须真正 inactive 才能改位点：会话超时默认 45s，等不到会静默不生效（实测 lag 仍为 6.5 万）
  local st=""
  for _ in $(seq 1 30); do
    st=$(docker exec ticketflow-kafka "$k/kafka-consumer-groups.sh" --bootstrap-server 127.0.0.1:9092 \
      --describe --group "$group" --state 2>/dev/null | awk -v g="$group" '$1==g{print $4}')
    [ "$st" = "Empty" ] && break
    sleep 3
  done
  docker exec ticketflow-kafka "$k/kafka-consumer-groups.sh" --bootstrap-server 127.0.0.1:9092 \
    --group "$group" --reset-offsets --to-latest --topic "$topic" --execute >/dev/null 2>&1 || true
  docker start docker-order-1 >/dev/null 2>&1
  local h=""
  for _ in $(seq 1 40); do
    h=$(docker inspect --format '{{.State.Health.Status}}' docker-order-1 2>/dev/null)
    [ "$h" = "healthy" ] && break
    sleep 3
  done
  echo ">> Kafka 积压已清，order 已重启（health=${h}）"
}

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
    kafka_purge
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
