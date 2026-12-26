#!/usr/bin/env bash
# =============================================================================
# 压测驱动：重置数据 → 跑场景 → 校验不变量 → 归档结果
#
# 用法：
#   scripts/loadtest/run.sh seed                    # 一次性：把座位池扩到 26 万（含原有共 28 万）
#   scripts/loadtest/run.sh reset                   # 每轮前：恢复可售状态、清订单、清 Redis/Kafka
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
  # 四类键必须都清：
  #   1) 压测节目相关（节目详情/座位位图/暗池/排队室/库存/限购计数）——键名里带 programId
  #   2) 下单幂等键 ticketflow-d_mai_order_request_{观演人id}_... —— 键名里【不带】programId，
  #      只按 *100000* 清会留下每单一个键，上一轮 10 分钟就能堆近百万个，
  #      最终把 Redis 顶到 maxmemory（noeviction）→ 之后所有座位锁写入直接报错。
  #   3) ORDER_MQ 成功标记 ticketflow-d_mai_order_mq_{orderNumber} —— 每单一个，TTL 170s，重跑前清掉省内存
  #   4) Redisson 延迟取消队列 redisson_delay_queue* —— 键名不含 programId，上一轮未消费的
  #      取消任务会留在队列里并在下一轮期间触发，必须在 reset 时一起清掉。
  for pattern in '*100000*' 'ticketflow-d_mai_order_request_*' \
                 'ticketflow-d_mai_order_mq_*' 'redisson_delay_queue*'; do
    docker exec ticketflow-redis redis-cli -a "$pwd" --no-auth-warning EVAL \
      "local ks=redis.call('keys',ARGV[1]); for i=1,#ks do redis.call('del',ks[i]) end; return #ks" 0 "$pattern" \
      2>/dev/null || true
  done
  # 清理后必须确认没有顶到上限，否则这一轮的所有数据都不可信
  local used limit
  used=$(docker exec ticketflow-redis redis-cli -a "$pwd" --no-auth-warning INFO memory 2>/dev/null | tr -d '\r' | awk -F: '/^used_memory:/{print $2}')
  limit=$(docker exec ticketflow-redis redis-cli -a "$pwd" --no-auth-warning INFO memory 2>/dev/null | tr -d '\r' | awk -F: '/^maxmemory:/{print $2}')
  if [ -n "$used" ] && [ -n "$limit" ] && [ "$limit" -gt 0 ]; then
    echo "[reset] Redis 清理后 used=$((used/1024/1024))MB / max=$((limit/1024/1024))MB"
    if [ "$used" -gt $((limit * 8 / 10)) ]; then
      echo "[reset][warn] Redis 已用超过 80%，存在写被拒（noeviction）风险"
    fi
  fi
}

sql_file() {
  local f="$1"
  [ -f "$f" ] || die "缺少 SQL 文件: $f"
  docker exec -i "$MYSQL_CONTAINER" mysql -uroot -p"$(mysql_pwd)" < "$f"
}

ensure_k6() { command -v k6 >/dev/null || die "未安装 k6（brew install k6）"; }

# 预热节目缓存：反复打 detail + 座位位图接口，直到 Redis 位图与渠道缓存就绪。
# 为什么要循环重试：program 刚重启时 StartupTask（布隆过滤器）可能还没跑完，
# 此时 detail 会返回 PROGRAM_NOT_FOUND，只打一次就永远等不到缓存。
# 当前座位状态以 Bitset 位图为权威（Hash 三区已退役）：
#   avail/sold 位图按座位总数生成，字节数 = ceil(EXPECTED_SEATS / 8)；
#   bitmap 接口负责初始化位图，余额票档查询/详情接口本身并不会写位图。
warmup() {
  local pwd B cap cid tok try
  pwd="$(redis_pwd)"
  B="${BASE_URL:-http://localhost:6085}"
  cap=$(curl -s -X POST "$B/ticketflow/user/user/captcha/check/need" -H 'Content-Type: application/json' -d '{}')
  cid=$(printf '%s' "$cap" | python3 -c 'import sys,json;print(json.load(sys.stdin)["data"]["captchaId"])' 2>/dev/null)
  tok=$(curl -s -X POST "$B/ticketflow/user/user/login" -H 'Content-Type: application/json' \
        -d "{\"mobile\":\"19900000000\",\"password\":\"Loadtest123!\",\"code\":\"0001\",\"captchaId\":\"$cid\"}" 2>/dev/null \
        | python3 -c 'import sys,json;print(json.load(sys.stdin)["data"]["token"])' 2>/dev/null)
  [ -n "$tok" ] || { echo "[warmup][warn] 登录失败，跳过预热"; return 1; }

  local expect="${EXPECTED_SEATS:-}"
  if [ -z "$expect" ]; then
    # 从 DB 实际读取座位总数，避免 fresh seed 与原 2 万座差异导致位图字节数对不上
    expect=$(docker exec "$MYSQL_CONTAINER" mysql -uroot -p"$(mysql_pwd)" -N -e "
      SELECT (SELECT COUNT(*) FROM ticketflow_program_0.d_seat_0
               WHERE program_id = 100000 AND ticket_category_id = 100002)
           + (SELECT COUNT(*) FROM ticketflow_program_1.d_seat_0
               WHERE program_id = 100000 AND ticket_category_id = 100002);" 2>/dev/null \
      | tr -d '[:space:]' || true)
    expect="${expect:-260000}"
  fi
  local expect_bytes=$(( (expect + 7) / 8 ))
  local avail_key="ticketflow-d_mai_program_{100000}_seat_avail_bm_100002"
  local sold_key="ticketflow-d_mai_program_{100000}_seat_sold_bm_100002"
  local ck="ticketflow-channel_data_0001"
  for try in $(seq 1 90); do
    # 每 3 秒重打一次，触发缓存重建（detail 失败就继续试）
    if [ $((try % 3)) -eq 1 ]; then
      curl -s -o /dev/null -X POST "$B/ticketflow/program/program/detail" \
        -H 'Content-Type: application/json' -H "token: $tok" -d '{"id":100000}'
      # 位图接口首次访问时由 SeatBitsetService 从 DB 拓扑初始化 avail/sold/topo
      curl -s -o /dev/null -X GET \
        "$B/ticketflow/program/seat/bitmap?programId=100000&ticketCategoryId=100002" \
        -H "token: $tok"
    fi
    local avail_len sold_len has
    avail_len=$(docker exec ticketflow-redis redis-cli -a "$pwd" --no-auth-warning \
        STRLEN "$avail_key" 2>/dev/null || echo 0)
    sold_len=$(docker exec ticketflow-redis redis-cli -a "$pwd" --no-auth-warning \
        STRLEN "$sold_key" 2>/dev/null || echo 0)
    has=$(docker exec ticketflow-redis redis-cli -a "$pwd" --no-auth-warning \
        EXISTS "$ck" 2>/dev/null || echo 0)
    if [ "${avail_len:-0}" = "$expect_bytes" ] && [ "${sold_len:-0}" = "$expect_bytes" ] \
        && [ "${has:-0}" = "1" ]; then
      echo ">> 缓存就绪，座位位图 ${avail_len} 字节（${expect} 座），网关渠道缓存 channel_data=1（Redis TTL 60m）"
      return 0
    fi
    sleep 1
  done
  echo "[warmup][warn] 缓存预热超时（期望位图 ${expect_bytes} 字节，实际 avail=${avail_len:-0} sold=${sold_len:-0}，channel_data=${has:-0}）"
  return 1
}

wait_healthy() {
  local container="$1" tries="${2:-40}" h=""
  for _ in $(seq 1 "$tries"); do
    h=$(docker inspect --format '{{.State.Health.Status}}' "$container" 2>/dev/null || true)
    [ "$h" = "healthy" ] && return 0
    sleep 3
  done
  return 1
}

# 每轮前重启 MySQL + 全部应用：
#   - MySQL 释放上一轮累积的连接/缓冲内存，避免 reset 删除大表时贴 cgroup 上限被 kill；
#   - order/program/gateway JVM 重置堆与本地缓存，避免上一轮尾流/取消风暴污染下一档；
#   - 同时清掉清 Redis 后残留的本地缓存（ProgramVo/座位拓扑/渠道 L1）。
restart_stack_clean() {
  echo ">> 重启 MySQL 与应用服务（清内存/本地缓存）..."
  docker compose -f docker/docker-compose.yml restart mysql >/dev/null 2>&1 || true
  wait_healthy ticketflow-mysql 30 || die "MySQL 重启后未就绪"
  docker compose -f docker/docker-compose.yml restart gateway user program order pay >/dev/null 2>&1 || true
  for c in docker-gateway-1 docker-user-1 docker-program-1 docker-order-1 docker-pay-1; do
    wait_healthy "$c" 40 || die "${c} 重启后未就绪"
  done
  echo ">> MySQL 与应用服务已重启"
}

# 清空某个消费组对应 topic 的积压：轮与轮之间必须从"空队列"开始。
# 当前有两条异步链路：
#   1) create_order -> order 建单消费组
#   2) ticketflow-program_inventory_projection -> program 库存投影消费组
# 只清 DB/Redis 不够：上一轮没消化的消息会在 reset 后继续被消费，污染下一轮座位/库存。
purge_group() {
  local group="$1" topic_pattern="$2" container="$3"
  local k=/opt/bitnami/kafka/bin
  local topic
  topic=$(docker exec ticketflow-kafka "$k/kafka-topics.sh" --bootstrap-server 127.0.0.1:9092 --list 2>/dev/null \
    | grep -m1 -E "$topic_pattern" || true)
  [ -n "$topic" ] || { echo "[reset] topic ${topic_pattern} 不存在，跳过 group=${group}"; return 0; }
  local lag
  lag=$(docker exec ticketflow-kafka "$k/kafka-consumer-groups.sh" --bootstrap-server 127.0.0.1:9092 \
    --describe --group "$group" 2>/dev/null \
    | awk 'NR>1 && $6 ~ /^[0-9]+$/ {s+=$6} END {print s+0}' || true)
  echo ">> Kafka 积压清理前 group=${group} topic=${topic} lag=${lag:-0}"
  [ "${lag:-0}" -eq 0 ] && return 0
  # 消费组必须 inactive 才能改位点：先停对应容器
  docker stop "$container" >/dev/null 2>&1 || true
  # 组必须真正 inactive 才能改位点：会话超时默认 45s，等不到会静默不生效
  local st=""
  for _ in $(seq 1 30); do
    st=$(docker exec ticketflow-kafka "$k/kafka-consumer-groups.sh" --bootstrap-server 127.0.0.1:9092 \
      --describe --group "$group" --state 2>/dev/null | awk -v g="$group" '$1==g{print $4}' || true)
    [ "$st" = "Empty" ] && break
    sleep 3
  done
  docker exec ticketflow-kafka "$k/kafka-consumer-groups.sh" --bootstrap-server 127.0.0.1:9092 \
    --group "$group" --reset-offsets --to-latest --topic "$topic" --execute >/dev/null 2>&1 || true
  docker start "$container" >/dev/null 2>&1 || true
  wait_healthy "$container" 20 || echo "[reset][warn] ${container} 重启后未就绪"
  echo ">> Kafka 积压已清并重启 ${container}（group=${group}）"
}

kafka_purge() {
  purge_group createOrderKafkaListener 'ticketflow-.*create_order' docker-order-1
  purge_group programInventoryProjectionListener 'ticketflow-program_inventory_projection' docker-program-1
}

# 每个场景跑完都自动核对一次，避免"跑得很快但超卖了"
verify_and_save() {
  mkdir -p "$OUT_DIR"
  sql_file scripts/loadtest/sql/verify.sql | tee "$OUT_DIR/verify-$1.txt"
  MYSQL_ROOT_PASSWORD="$(mysql_pwd)" REDIS_PASSWORD="$(redis_pwd)" \
    python3 tools/tfctl/tfctl.py invariants --program-id 100000 | tee "$OUT_DIR/invariants-$1.txt"
}

cmd="${1:-help}"
shift || true

case "$cmd" in
  seed)
    ensure_k6
    echo ">> 写入压测节目 100000 与票档 100002..."
    sql_file scripts/loadtest/sql/seed_program.sql
    echo ">> 扩容座位池（新增 26 万，与原有 2 万合计 28 万）与票档库存（30 万）..."
    sql_file scripts/loadtest/sql/seed_capacity.sql
    echo ">> 写入 300 个压测用户、手机映射与观演人..."
    python3 scripts/loadtest/sql/seed_loadtest_users.py \
      | docker exec -i "$MYSQL_CONTAINER" mysql -uroot -p"$(mysql_pwd)"
    ;;

  reset)
    restart_stack_clean
    echo ">> 重置 program 100000 的库存/座位/订单..."
    sql_file scripts/loadtest/sql/reset.sql
    echo ">> 清理该节目的 Redis 缓存（座位位图/暗池/排队室/库存/详情/幂等键）..."
    redis_clean
    kafka_purge
    # kafka_purge 只重启被清理的容器；再等所有应用就绪后做缓存预热
    for c in docker-gateway-1 docker-user-1 docker-program-1 docker-order-1 docker-pay-1; do
      wait_healthy "$c" 40 || die "${c} 未就绪"
    done
    warmup || exit 1
    ;;

  verify)
    MYSQL_ROOT_PASSWORD="$(mysql_pwd)" REDIS_PASSWORD="$(redis_pwd)" \
      python3 tools/tfctl/tfctl.py invariants --program-id 100000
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
      restart_stack_clean
      sql_file scripts/loadtest/sql/reset.sql >/dev/null
      redis_clean
      kafka_purge
      for c in docker-gateway-1 docker-user-1 docker-program-1 docker-order-1 docker-pay-1; do
        wait_healthy "$c" 40 || die "${c} 未就绪"
      done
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
