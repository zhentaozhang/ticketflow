#!/bin/bash
# =============================================================================
# TicketFlow 一键构建 + 启动脚本（本地 Docker 容器化）
#
# 用法：
#   ./docker/build.sh            # 默认：打包 jar -> 构建镜像 -> 后台启动整套系统
#   ./docker/build.sh images     # 只打包 + 构建镜像，不启动容器
#   ./docker/build.sh down       # 停止容器（数据卷保留）
#   ./docker/build.sh ps         # 查看容器状态
#   ./docker/build.sh logs <svc> # 查看某服务日志（如 program）
#
# 环境要求：Docker Desktop / docker compose、Java 25+、Maven 3.8+
# =============================================================================
set -euo pipefail
cd "$(dirname "$0")/.."          # 仓库根目录
COMPOSE="docker compose -f docker/docker-compose.yml"

# 当前 commit（用于镜像 OCI 可追溯标签；无 git 环境时回退 unknown）
GIT_SHA="$(git rev-parse --short HEAD 2>/dev/null || echo unknown)"
# 镜像 source 标签：有 remote 就用 remote 地址，没有就留空（不写死某个托管平台）
SOURCE_URL="$(git config --get remote.origin.url 2>/dev/null \
  | sed -E 's#^git@([^:]+):#https://\1/#; s#\.git$##' || true)"

# 全部 7 个微服务
SVC_LIST=(gateway user base-data customize program order pay)
SVC_MODULES="$(printf "ticketflow-server/ticketflow-%s-service," "${SVC_LIST[@]}" | sed 's/,$//')"

# 支付宝本地密钥：不存在则现场生成自签密钥对（docker/app/pay.env 已 gitignore，不入库）
ensure_pay_env() {
  if [ ! -f docker/app/pay.env ]; then
    bash "$(dirname "$0")/../scripts/gen-pay-env.sh"
  fi
}

# 宿主机 Maven 打包 + 暂存 fat-jar（并适配容器网络内的 MySQL 地址）
package_and_stage() {
  echo ">> [1/3] Maven 打包（-DskipTests；程序/订单等使用 -exec 分类器 fat-jar）..."
  mvn -B -q -DskipTests -Dmaven.test.skip=true \
      -pl "${SVC_MODULES}" -am package -T 4

  echo ">> [2/3] 暂存 fat-jar..."
  for svc in "${SVC_LIST[@]}"; do
    dir="ticketflow-server/ticketflow-${svc}-service/target"
    if [ -f "${dir}/ticketflow-${svc}-service-0.0.1-SNAPSHOT-exec.jar" ]; then
      jar="${dir}/ticketflow-${svc}-service-0.0.1-SNAPSHOT-exec.jar"
    elif [ -f "${dir}/ticketflow-${svc}-service-0.0.1-SNAPSHOT.jar" ]; then
      jar="${dir}/ticketflow-${svc}-service-0.0.1-SNAPSHOT.jar"
    else
      echo "  !! 缺少 ${svc} fat-jar（${dir}），请检查 Maven 打包" >&2
      exit 1
    fi
    staged="docker/app/jars/${svc}/app.jar"
    mkdir -p "$(dirname "${staged}")"
    cp "${jar}" "${staged}"
    echo "  [ok] ${svc} ($(du -h "${staged}" | cut -f1))"
  done
}

case "${1:-up}" in
  down)   $COMPOSE down; exit 0 ;;
  ps)     $COMPOSE ps;   exit 0 ;;
  logs)   shift; $COMPOSE logs -f --tail=200 "$@"; exit 0 ;;
  images)
    ensure_pay_env
    package_and_stage
    echo ">> [3/3] docker compose build（仅构建镜像，GIT_SHA=${GIT_SHA}）..."
    $COMPOSE build --build-arg GIT_SHA="${GIT_SHA}" --build-arg SOURCE_URL="${SOURCE_URL}"
    echo ">> 镜像构建完成（未启动容器）。"
    exit 0
    ;;
  up) ;;
  *) echo "用法: $0 [up|images|down|ps|logs <svc>]" >&2; exit 2 ;;
esac

ensure_pay_env
package_and_stage

echo ">> [3/3] docker compose build && up -d ...（GIT_SHA=${GIT_SHA}）"
$COMPOSE build --build-arg GIT_SHA="${GIT_SHA}" --build-arg SOURCE_URL="${SOURCE_URL}"
$COMPOSE up -d

echo ""
echo ">> 完成。"
echo "   状态查看 : ./docker/build.sh ps"
echo "   日志查看 : ./docker/build.sh logs program"
echo "   Nacos    : http://localhost:8848/nacos"
echo "   网关     : http://localhost:6085（doc.html 聚合文档）"
