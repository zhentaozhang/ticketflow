#!/usr/bin/env bash
# =============================================================================
# 构建前端静态产物并导出给 nginx 镜像使用
#
# 用法：
#   scripts/build-web.sh              # 安装依赖 + 生产构建 + 导出 docker/nginx/dist
#   scripts/build-web.sh --no-install # 跳过依赖安装（node_modules 已在）
#
# 说明：
#   - 打包命令优先 npm（仓库有 package-lock.json），没有 lock 时回退 pnpm。
#   - 生产环境要求 vue3 的 .env 里 VITE_APP_BASE_API=/api，由 nginx 反代到网关；
#     VITE_SIGN_FLAG 应为 false（签名私钥打包进 bundle 等于公开，不能当认证边界）。
#   - 导出目录 docker/nginx/dist 已 gitignore，只用于镜像构建。
# =============================================================================
set -euo pipefail

cd "$(dirname "$0")/.."

INSTALL=1
while [ $# -gt 0 ]; do
  case "$1" in
    --no-install) INSTALL=0; shift ;;
    -h|--help) sed -n '2,16p' "$0"; exit 0 ;;
    *) echo "未知参数: $1" >&2; exit 2 ;;
  esac
done

[ -d vue3 ] || { echo "[build-web] 找不到 vue3 目录" >&2; exit 1; }

log() { printf '\n[build-web] %s\n' "$*"; }

log "1/3 安装依赖"
if [ "$INSTALL" -eq 1 ]; then
  if [ -f vue3/pnpm-lock.yaml ] && command -v pnpm >/dev/null 2>&1; then
    ( cd vue3 && pnpm install --frozen-lockfile )
  elif [ -f vue3/package-lock.json ]; then
    ( cd vue3 && npm ci --no-audit --no-fund )
  else
    ( cd vue3 && npm install --no-audit --no-fund )
  fi
else
  log "跳过依赖安装（--no-install）"
fi

log "2/3 生产构建"
if [ -f vue3/pnpm-lock.yaml ] && command -v pnpm >/dev/null 2>&1; then
  ( cd vue3 && pnpm run build )
else
  ( cd vue3 && npm run build )
fi

[ -d vue3/dist ] || { echo "[build-web] 构建结束但没有 vue3/dist" >&2; exit 1; }

log "3/3 导出到 docker/nginx/dist"
rm -rf docker/nginx/dist
mkdir -p docker/nginx/dist
cp -R vue3/dist/. docker/nginx/dist/

SIZE="$(du -sh docker/nginx/dist | cut -f1)"
COUNT="$(find docker/nginx/dist -type f | wc -l | tr -d ' ')"
echo "[build-web] 完成：$COUNT 个文件，$SIZE"
echo "[build-web] 下一步：scripts/deploy-one-server.sh --with-web"