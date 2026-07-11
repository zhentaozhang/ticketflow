#!/usr/bin/env bash
# =============================================================================
# 生成本地联调用的 docker/app/pay.env（含一次性自签 RSA 密钥）
#
# 用法：
#   scripts/gen-pay-env.sh            # 不存在时生成
#   scripts/gen-pay-env.sh --force    # 覆盖已存在的文件（先备份）
#
# 为什么不在仓库里放示例密钥：
#   以前 docker/app/pay.env.example 里带了一对完整的 2048 位私钥/公钥。
#   虽然是构造出来的占位值、不是真实商户，但任何扫描器都会把它当泄露私钥报，
#   而且「复制 example 就能跑」会让本地私钥长期散落在各台机器上。
#   改成每次生成：密钥只存在于本机 docker/app/pay.env（已 gitignore）。
#
# 生成的是支付宝沙箱联调用的自签密钥，能保证 pay 服务启动与本地回调链路可跑通；
# 接真实沙箱/生产请在支付宝开放平台申请密钥后替换本文件。
# =============================================================================
set -euo pipefail

cd "$(dirname "$0")/.."

OUT="docker/app/pay.env"
FORCE=0
while [ $# -gt 0 ]; do
  case "$1" in
    --force|-f) FORCE=1; shift ;;
    -h|--help) sed -n '2,18p' "$0"; exit 0 ;;
    *) echo "未知参数: $1" >&2; exit 2 ;;
  esac
done

if [ -e "$OUT" ] && [ "$FORCE" -ne 1 ]; then
  echo "[pay-env] $OUT 已存在，保持不动（重建请加 --force，先自行备份）"
  exit 0
fi

if ! command -v openssl >/dev/null 2>&1; then
  echo "[pay-env] 缺少 openssl，无法生成密钥" >&2
  exit 1
fi

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

# PKCS#8 私钥（BEGIN PRIVATE KEY），与支付宝 SDK 期望的格式一致
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 \
  -out "$TMP/private.pem" >/dev/null 2>&1
openssl pkey -in "$TMP/private.pem" -pubout -out "$TMP/public.pem" >/dev/null 2>&1

# PEM 多行 → 单行 + \n 转义（docker compose 的 env_file 会还原成真实换行）
flatten() {
  awk 'NF {printf "%s\\n", $0}' "$1" | sed 's/\\n$//'
}

{
  echo "# 本文件由 scripts/gen-pay-env.sh 生成，已被 .gitignore 忽略，不要提交。"
  echo "# 换真实商户密钥：在支付宝开放平台申请后直接改这里的两个 PEM 值。"
  echo "ALIPAY_APP_ID=2021000000000000"
  echo "ALIPAY_SELLER_ID=2088000000000000"
  echo ""
  printf 'ALIPAY_MERCHANT_PRIVATE_KEY="%s"\n' "$(flatten "$TMP/private.pem")"
  echo ""
  printf 'ALIPAY_PUBLIC_KEY="%s"\n' "$(flatten "$TMP/public.pem")"
} > "$OUT"

chmod 600 "$OUT"
echo "[pay-env] 已生成 ${OUT}（本机自签密钥，权限 600）"
