#!/usr/bin/env bash
# =============================================================================
# 调优对照实验：只改运行时配置，不动 Java 代码
#
#   tune.sh tuned     并发闸 200→800 + 全局令牌桶 1000→3000 + 热点服务堆 512m→1g
#   tune.sh revert    从备份还原并重启
#
# 备份：/tmp/docker-compose.yml.bak
# 结论里必须标注：这是"配置实验"，Java 代码未变。
# =============================================================================
set -euo pipefail
cd "$(dirname "$0")/../.."

COMPOSE="docker compose -f docker/docker-compose.yml"
BAK=/tmp/docker-compose.yml.bak

backup() { [ -f "$BAK" ] || cp docker/docker-compose.yml "$BAK"; }

wait_healthy() {
  local svc="$1" c="docker-${1}-1" h=""
  for _ in $(seq 1 60); do
    h=$(docker inspect --format '{{.State.Health.Status}}' "$c" 2>/dev/null || true)
    [ "$h" = "healthy" ] && { echo ">> $svc healthy"; return 0; }
    sleep 2
  done
  echo "[warn] $svc 未就绪 (health=$h)"
}

case "${1:-help}" in
  tuned)
    backup
    python3 - <<'PY'
p = 'docker/docker-compose.yml'
s = open(p, encoding='utf-8').read()

# 1) 网关并发闸 200 → 800（实测瓶颈：rate.permits=200 在 500rps 后开始拒绝）
s = s.replace('''      OTEL_SERVICE_NAME: gateway
      JAVA_OPTS: "-Xms192m -Xmx384m -XX:MaxMetaspaceSize=256m"''',
'''      OTEL_SERVICE_NAME: gateway
      JAVA_OPTS: "-Xms256m -Xmx512m -XX:MaxMetaspaceSize=320m"
      RATE_PERMITS: "800"
      RATE_DISTRIBUTED_QPS: "3000"
      RATE_DISTRIBUTED_BURST: "6000"''')

# 2) 两个热点服务堆 512m → 1g（并发闸放开后，GC 会是下一个墙）
s = s.replace('JAVA_OPTS: "-Xms256m -Xmx512m -XX:MaxMetaspaceSize=300m"',
              'JAVA_OPTS: "-Xms512m -Xmx1g -XX:MaxMetaspaceSize=384m"')
open(p, 'w', encoding='utf-8').write(s)
PY
    $COMPOSE up -d gateway program order >/dev/null
    wait_healthy gateway; wait_healthy program; wait_healthy order
    ;;

  revert)
    [ -f "$BAK" ] || { echo "没有备份，无法还原"; exit 1; }
    cp "$BAK" docker/docker-compose.yml
    $COMPOSE up -d gateway program order >/dev/null
    wait_healthy gateway; wait_healthy program; wait_healthy order
    ;;

  *)
    sed -n '2,12p' "$0"
    ;;
esac
