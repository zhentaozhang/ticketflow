#!/usr/bin/env bash
# =============================================================================
# TicketFlow 最小联调冒烟（需要整套服务已启动）
#
# 覆盖：验证码凭据 -> 注册/登录 -> 节目详情 -> 我的订单列表 -> 退出
# 这是为了防止「单元测试/静态检查全绿，但登录字段没透传、整站不可用」。
#
# 前置：
#   1) docker compose 已启动 gateway/program/order/user
#   2) ALWAYS_VERIFY_CAPTCHA=0（脚本无法自动完成滑块）
#   3) 数据库已执行 sql/cloud 初始化，且存在 seed 节目 id=4
#
# 用法：
#   GATEWAY_URL=http://127.0.0.1:6085 scripts/smoke-core.sh
# =============================================================================
set -euo pipefail

GATEWAY_URL="${GATEWAY_URL:-http://127.0.0.1:6085}"
MOBILE="${SMOKE_MOBILE:-139$(date +%H%M%S)00}"
PASSWORD="${SMOKE_PASSWORD:-Smoke1234!}"
PROGRAM_ID="${SMOKE_PROGRAM_ID:-4}"

post() {
  local path="$1"
  local body="$2"
  curl -fsS --max-time 10 \
    -H 'Content-Type: application/json' \
    -H 'code: 0001' \
    -X POST "${GATEWAY_URL}${path}" \
    -d "${body}"
}

assert_ok() {
  local name="$1"
  local response="$2"
  local code
  code="$(jq -r '.code // empty' <<<"${response}")"
  if [ "${code}" != "0" ]; then
    echo "[smoke] ${name} 失败: ${response}" >&2
    exit 1
  fi
  echo "[smoke] ${name} ok"
}

captcha_body="$(post /ticketflow/user/user/captcha/check/need '{}')"
assert_ok "captcha/check/need" "${captcha_body}"
if [ "$(jq -r '.data.verifyCaptcha' <<<"${captcha_body}")" != "false" ]; then
  echo "[smoke] 服务端要求滑块验证；请以 ALWAYS_VERIFY_CAPTCHA=0 启动 user-service 后重跑" >&2
  exit 1
fi
captcha_id="$(jq -r '.data.captchaId' <<<"${captcha_body}")"

register_body="$(post /ticketflow/user/user/register \
  "$(jq -nc --arg mobile "${MOBILE}" --arg password "${PASSWORD}" --arg captchaId "${captcha_id}" \
    '{mobile:$mobile,password:$password,confirmPassword:$password,captchaId:$captchaId}')")"
register_code="$(jq -r '.code' <<<"${register_body}")"
if [ "${register_code}" = "0" ]; then
  echo "[smoke] register ok"
elif [ "${register_code}" = "200302" ]; then
  echo "[smoke] register skipped (手机号已存在)"
else
  echo "[smoke] register 失败: ${register_body}" >&2
  exit 1
fi

# 注册会消费上一枚 captchaId；登录重新取一枚
captcha_body="$(post /ticketflow/user/user/captcha/check/need '{}')"
captcha_id="$(jq -r '.data.captchaId' <<<"${captcha_body}")"
login_body="$(post /ticketflow/user/user/login \
  "$(jq -nc --arg mobile "${MOBILE}" --arg password "${PASSWORD}" --arg captchaId "${captcha_id}" \
    '{mobile:$mobile,password:$password,code:"0001",captchaId:$captchaId}')")"
assert_ok "login" "${login_body}"
token="$(jq -r '.data.token // empty' <<<"${login_body}")"
user_id="$(jq -r '.data.userId // empty' <<<"${login_body}")"
if [ -z "${token}" ] || [ -z "${user_id}" ]; then
  echo "[smoke] login 响应缺少 token/userId: ${login_body}" >&2
  exit 1
fi

detail_body="$(curl -fsS --max-time 10 \
  -H 'Content-Type: application/json' -H 'code: 0001' -H "token: ${token}" \
  -X POST "${GATEWAY_URL}/ticketflow/program/program/detail" \
  -d "$(jq -nc --arg id "${PROGRAM_ID}" '{id:$id}')")"
assert_ok "program/detail" "${detail_body}"
if [ "$(jq -r '.data.id' <<<"${detail_body}")" != "${PROGRAM_ID}" ]; then
  echo "[smoke] 详情返回的节目 id 不是 ${PROGRAM_ID}: ${detail_body}" >&2
  exit 1
fi

order_body="$(curl -fsS --max-time 10 \
  -H 'Content-Type: application/json' -H 'code: 0001' -H "token: ${token}" \
  -X POST "${GATEWAY_URL}/ticketflow/order/order/select/list" \
  -d "$(jq -nc --arg userId "${user_id}" '{userId:$userId,page:1,size:10}')")"
assert_ok "order/select/list" "${order_body}"

post /ticketflow/user/user/logout "$(jq -nc --arg token "${token}" '{code:"0001",token:$token}')" >/dev/null
echo "[smoke] all passed (mobile=${MOBILE})"
