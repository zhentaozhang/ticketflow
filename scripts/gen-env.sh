#!/usr/bin/env bash
# =============================================================================
# 生成单机部署所需的强随机密钥（写入 docker/.env，docker compose 会自动加载）
#
# 用法：
#   scripts/gen-env.sh                  # 生成 docker/.env
#   scripts/gen-env.sh --force          # 覆盖已存在的 docker/.env
#   scripts/gen-env.sh --out path/.env  # 指定输出文件
#
# 为什么需要：docker-compose.yml 里的默认值（ticketflow-dev-internal-token 等）
# 是仓库公开的字符串，任何人拿到源码就能伪造内部令牌、伪造登录态签名。
# 内部令牌与会话密钥有启动期占位符校验（见 FilterAutoConfiguration /
# RedisCacheAutoConfig），但「开发默认值」只会告警不会拒绝启动 —— 上线前必须换掉。
#
# 注意：MYSQL_ROOT_PASSWORD / MYSQL_PASSWORD 只在**数据卷首次初始化**时生效。
# 已有数据卷时改这两个值不会改库内口令，反而会让应用连不上，需要先备份再改库。
# =============================================================================
set -euo pipefail

FORCE=0
OUT="docker/.env"
while [ $# -gt 0 ]; do
  case "$1" in
    --force|-f) FORCE=1; shift ;;
    --out) OUT="${2:?--out 需要路径}"; shift 2 ;;
    -h|--help) sed -n '2,20p' "$0"; exit 0 ;;
    *) echo "未知参数: $1" >&2; exit 2 ;;
  esac
done

if [ -e "$OUT" ] && [ "$FORCE" -ne 1 ]; then
  echo "[gen-env] $OUT 已存在，拒绝覆盖（确需重建请加 --force，并先备份 docker/.env）" >&2
  exit 1
fi

rand_hex() {
  # 32 字节随机 → 64 个十六进制字符；不依赖 openssl 之外的任何工具
  od -An -tx1 -N"$1" /dev/urandom | tr -d ' \n'
}

DB_PASS="$(rand_hex 24)"
mkdir -p "$(dirname "$OUT")"

umask 077
cat > "$OUT" <<EOF
# 由 scripts/gen-env.sh 于 $(date '+%Y-%m-%d %H:%M:%S %z') 生成
# 本文件含真实密钥，已被 .gitignore 忽略，不要提交、不要贴进聊天/工单。

# ---- 数据库（仅在数据卷首次初始化时生效；已有数据时改动会导致应用连不上）----
MYSQL_ROOT_PASSWORD=${DB_PASS}
MYSQL_USER=root
MYSQL_PASSWORD=${DB_PASS}

# ---- 中间件 ----
REDIS_PASSWORD=$(rand_hex 24)
REDIS_MAXMEMORY=1gb

# ---- 应用安全（网关与各服务必须一致，否则内部调用 403 / 登录态校验失败）----
INTERNAL_TOKEN=$(rand_hex 32)
SESSION_SIGN_SECRET=$(rand_hex 32)
# order-service 在 pro profile 下拒绝默认/短票面签名密钥，必须生成 >=32 位随机值
TICKETFLOW_TICKET_HMAC_SECRET=$(rand_hex 32)
# 网关验签 / 节目服务签发虚拟排队室准入通行证共用；pro profile 同样拒绝默认/短密钥
WAITING_ROOM_PASS_SECRET=$(rand_hex 32)

# ---- Nacos 认证（默认关闭；开启前必须已有可用账号，否则注册中心直接不可用）----
# 实测 nacos-server:v2.4.0 的 standalone(内嵌 derby) 不预置 nacos/nacos，
# 置 true 后登录会返回 "User nacos not found"，所有服务无法注册。
# 以下四项先备好，等账号就绪再改 NACOS_AUTH_ENABLE=true。
NACOS_AUTH_ENABLE=false
NACOS_AUTH_TOKEN=$(head -c 48 /dev/urandom | base64 | tr -d '\n')
NACOS_AUTH_IDENTITY_VALUE=$(rand_hex 24)
# 服务端登录 Nacos 用的账号。认证关闭时必须留空：客户端只要拿到非空用户名就会尝试登录，
# 而 standalone Nacos 没有预置 nacos/nacos，会导致所有服务注册失败。
NACOS_USERNAME=
NACOS_PASSWORD=

# ---- 功能开关 ----
# 接口文档（/v3/api-docs、/doc.html、/knife4j）默认关闭：这些路径在 InternalTokenFilter
# 的放行名单里，经网关可被匿名访问，等于对外公布全部端点（含运维接口）。仅内网排障时临时置 true。
API_DOCS_ENABLED=false
ENABLE_OTEL=false
# 登录/注册是否强制图形验证码（只有 user-service 读）。默认 1 = 永远验证，
# 压测或联调时可置 0 由 QPS 阈值决定是否弹码。
ALWAYS_VERIFY_CAPTCHA=1

# ---- 对外地址（上线必改）----
# 支付渠道回调由支付宝/微信从公网发起，必须是外部可访问的地址。
# 走 nginx 反代时写 https://你的域名（不要带 /ticketflow 后缀，compose 会自动拼接 /ticketflow/order/order/alipay/notify）；
# 直连网关时写 http://公网IP:6085 —— 但生产不建议把 6085 暴露到公网。
PUBLIC_BASE_URL=http://127.0.0.1:6085
# 支付完成后浏览器跳转的前端地址（--with-web 部署时通常是 https://域名/order/paySuccess）
PUBLIC_WEB_URL=http://127.0.0.1:8080
# 前端站点对外端口（compose 的 web 服务，HTTP，保留给本地联调）
WEB_PORT=8080
# HTTPS 端口。正式上线把 WEB_PORT 映射到 80、WEB_TLS_PORT 映射到 443。
WEB_TLS_PORT=8443
# 证书 CN/SAN，仅在没挂载正式证书、需要生成自签兜底时使用
TLS_COMMON_NAME=localhost
# true=80 端口整站 301 到 https（/healthz 例外，供探活）；本地联调建议 false
TLS_FORCE_REDIRECT=false
EOF
umask 022
chmod 600 "$OUT"

echo "[gen-env] 已写入 ${OUT}（权限 600）"
echo "[gen-env] 提醒：数据库口令只在空数据卷首次启动时生效；已有数据卷请勿直接改这两项。"
