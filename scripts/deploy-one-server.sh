#!/usr/bin/env bash
# =============================================================================
# 单机一键部署（「一台服务器给了就能起来」的最小闭环）
#
# 用法：
#   scripts/deploy-one-server.sh              # 构建 + 启动 + 健康检查（后端）
#   scripts/deploy-one-server.sh --with-web   # 连前端一起构建并启动（对外 8080）
#   scripts/deploy-one-server.sh --no-build   # 只用已有镜像启动（发布回滚场景）
#   scripts/deploy-one-server.sh --ops        # 额外拉起 ops profile（ES / 监控）
#
# 做的事：
#   1. 前置检查：docker / docker compose / mvn / node（--with-web）
#   2. 缺少 docker/.env 时提示先跑 scripts/gen-env.sh（不自动生成，避免把强口令
#      写进一个已有数据卷的旧库，导致应用连不上）
#   3. mvn package → docker/build.sh 构建后端镜像；--with-web 时再构建前端与 web 镜像
#   4. docker compose up -d，等待所有 healthcheck 转为 healthy
#   5. 冒烟：网关 actuator/health（--with-web 时加前端 /healthz）
#
# 不做的事：不建 Git 提交、不改数据库口令、不碰已有数据卷。
# =============================================================================
set -euo pipefail

cd "$(dirname "$0")/.."

BUILD=1
PROFILES=""
WEB=0
while [ $# -gt 0 ]; do
  case "$1" in
    --no-build) BUILD=0; shift ;;
    --ops) PROFILES="--profile ops"; shift ;;
    --with-web) WEB=1; shift ;;
    -h|--help) sed -n '2,24p' "$0"; exit 0 ;;
    *) echo "未知参数: $1" >&2; exit 2 ;;
  esac
done

COMPOSE=(docker compose -f docker/docker-compose.yml)
GATEWAY_PORT="${GATEWAY_PORT:-6085}"
WEB_PORT="${WEB_PORT:-8080}"
WEB_TLS_PORT="${WEB_TLS_PORT:-8443}"
if [ "$WEB" -eq 1 ]; then
  PROFILES="--profile web $PROFILES"
fi

log() { printf '\n[deploy] %s\n' "$*"; }
die() { printf '\n[deploy][FAIL] %s\n' "$*" >&2; exit 1; }

log "1/6 前置检查"
command -v docker >/dev/null || die "未安装 docker"
docker compose version >/dev/null || die "未安装 docker compose 插件"
docker info >/dev/null 2>&1 || die "docker daemon 未运行"
if [ "$BUILD" -eq 1 ]; then
  command -v mvn >/dev/null || die "未安装 maven（或使用 --no-build）"
fi
if [ "$WEB" -eq 1 ] && [ "$BUILD" -eq 1 ]; then
  command -v node >/dev/null || die "未安装 node（构建前端需要，或用 --no-build 复用已有镜像/产物）"
fi
[ -f docker/.env ] || die "缺少 docker/.env：请先执行 scripts/gen-env.sh（生成强随机密钥）"

log "2/6 构建后端与镜像"
if [ "$BUILD" -eq 1 ]; then
  bash docker/build.sh images
else
  log "跳过后端打包与镜像构建（--no-build）"
fi
if [ "$WEB" -eq 1 ]; then
  if [ "$BUILD" -eq 1 ]; then
    bash scripts/build-web.sh
    docker compose -f docker/docker-compose.yml --profile web build web
  else
    log "跳过前端构建与 web 镜像构建（--no-build）"
  fi
fi

log "3/6 启动容器"
"${COMPOSE[@]}" $PROFILES up -d --no-build

log "4/6 等待健康检查（最长 6 分钟）"
deadline=$(( $(date +%s) + 360 ))
while :; do
  # 统计 unhealthy / starting / healthy
  status="$("${COMPOSE[@]}" $PROFILES ps --format '{{.Name}} {{.Health}}' 2>/dev/null || true)"
  starting=$(printf '%s\n' "$status" | grep -c 'starting' || true)
  unhealthy=$(printf '%s\n' "$status" | grep -c 'unhealthy' || true)
  if [ "$unhealthy" -gt 0 ]; then
    printf '%s\n' "$status" | grep 'unhealthy'
    die "存在 unhealthy 容器，查看日志：docker compose -f docker/docker-compose.yml logs <服务名>"
  fi
  if [ "$starting" -eq 0 ] && [ -n "$status" ]; then
    break
  fi
  if [ "$(date +%s)" -gt "$deadline" ]; then
    printf '%s\n' "$status"
    die "等待健康检查超时"
  fi
  sleep 5
done
printf '%s\n' "$status"

log "5/6 冒烟检查"
health="$(curl -fsS --max-time 5 "http://127.0.0.1:${GATEWAY_PORT}/actuator/health" || true)"
if printf '%s' "$health" | grep -q '"status":"UP"'; then
  echo "[deploy] 网关健康：$health"
else
  die "网关健康检查失败：${health:-无响应}"
fi
if [ "$WEB" -eq 1 ]; then
  web_code="$(curl -s -o /dev/null -w '%{http_code}' --max-time 5 "http://127.0.0.1:${WEB_PORT}/healthz" || true)"
  [ "$web_code" = "200" ] || die "前端站点健康检查失败：HTTP ${web_code:-无响应}"
  echo "[deploy] 前端站点健康：HTTP $web_code"
  # TLS 用 -k：默认是自签兜底证书，正式证书是否配好由人工在浏览器/openssl 侧确认
  tls_code="$(curl -sSk -o /dev/null -w '%{http_code}' --max-time 5 "https://127.0.0.1:${WEB_TLS_PORT}/healthz" || true)"
  if [ "$tls_code" = "200" ]; then
    echo "[deploy] HTTPS 入口健康：HTTP $tls_code（端口 ${WEB_TLS_PORT}）"
  else
    echo "[deploy] 警告：HTTPS 入口不可用（HTTP ${tls_code:-无响应}），检查 docker/nginx/certs 与 WEB_TLS_PORT 映射"
  fi
fi

log "6/6 部署完成"
cat <<EOF

  对外入口（网关直连）：http://<服务器IP>:${GATEWAY_PORT}
$( [ "$WEB" -eq 1 ] && printf '  用户访问地址（前端）：http://<服务器IP>:%s  /  https://<服务器IP>:%s\n' "$WEB_PORT" "$WEB_TLS_PORT" || printf '  前端：未部署（加 --with-web 可一并构建并启动 web 容器）\n' )
$( [ "$WEB" -eq 1 ] && printf '  正式证书：把 fullchain.pem + privkey.pem 放进 docker/nginx/certs/ 后 restart web（当前为空则用自签兜底）\n' )
  日志：docker compose -f docker/docker-compose.yml logs -f gateway
  备份：scripts/backup-mysql.sh（建议加入 crontab）
  首次部署后务必执行：
    - 把 docker/.env 的 PUBLIC_BASE_URL / PUBLIC_WEB_URL 改成真实域名（支付回调依赖它）
    - 反向代理/证书：生产建议在该机器前置 Nginx/Caddy 做 TLS，再把 6085 收敛到内网
EOF