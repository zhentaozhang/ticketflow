#!/usr/bin/env bash
# =============================================================================
# TicketFlow 最小联调冒烟（需要整套服务已启动）
#
# 覆盖：验证码 -> 注册/登录 -> 首页 -> 详情 -> 座位 -> 观演人 ->
#       V2 下单 -> 异步落单轮询 -> 订单详情 -> 取消 -> 订单列表 -> 退出
#
# 这是为了防止「单元测试/静态检查全绿，但登录字段没透传、整站不可用」。
#
# 前置：
#   1) docker compose 已启动 gateway/user/base-data/program/order（支付链路可选）
#   2) ALWAYS_VERIFY_CAPTCHA=0（脚本无法自动完成滑块）
#   3) 数据库已执行 sql/cloud 初始化；seed 节目 id=4 带 2 个演示座位
#
# 可选：
#   SMOKE_WITH_PAY=1    额外调 order/pay 和 order/pay/check（需要 pay-service 与支付宝沙箱网络）
# =============================================================================
set -euo pipefail

GATEWAY_URL="${GATEWAY_URL:-http://127.0.0.1:6085}"
MOBILE="${SMOKE_MOBILE:-139$(date +%H%M%S)00}"
PASSWORD="${SMOKE_PASSWORD:-Smoke1234!}"
PROGRAM_ID="${SMOKE_PROGRAM_ID:-4}"
WITH_PAY="${SMOKE_WITH_PAY:-0}"

post() {
  local path="$1"
  local body="$2"
  curl -fsS --max-time 10 \
    -H 'Content-Type: application/json' \
    -H 'code: 0001' \
    -X POST "${GATEWAY_URL}${path}" \
    -d "${body}"
}

post_auth() {
  local path="$1"
  local body="$2"
  curl -fsS --max-time 15 \
    -H 'Content-Type: application/json' \
    -H 'code: 0001' \
    -H "token: ${token}" \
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

# ---------------------------------------------------------------------------
# 1. 验证码 + 注册 + 登录
# ---------------------------------------------------------------------------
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

# ---------------------------------------------------------------------------
# 2. 首页 + 详情 + 座位
# ---------------------------------------------------------------------------
home_body="$(post_auth /ticketflow/program/program/home/list '{"parentProgramCategoryIds":[1,2,3]}')"
assert_ok "program/home/list" "${home_body}"

detail_body="$(post_auth /ticketflow/program/program/detail \
  "$(jq -nc --arg id "${PROGRAM_ID}" '{id:$id}')")"
assert_ok "program/detail" "${detail_body}"
if [ "$(jq -r '.data.id' <<<"${detail_body}")" != "${PROGRAM_ID}" ]; then
  echo "[smoke] 详情返回的节目 id 不是 ${PROGRAM_ID}: ${detail_body}" >&2
  exit 1
fi

seat_body="$(post_auth /ticketflow/program/seat/relate/info \
  "$(jq -nc --arg id "${PROGRAM_ID}" '{programId:$id}')")"
assert_ok "seat/relate/info" "${seat_body}"
seat_json="$(jq -c '[.data.seatVoMap[]?[]?] | first // empty' <<<"${seat_body}")"
if [ -z "${seat_json}" ] || [ "${seat_json}" = "null" ]; then
  echo "[smoke] 没有可用座位，请确认 seed 已执行且包含节目 ${PROGRAM_ID} 的座位: ${seat_body}" >&2
  exit 1
fi
seat_id="$(jq -r '.id' <<<"${seat_json}")"
seat_category_id="$(jq -r '.ticketCategoryId' <<<"${seat_json}")"
seat_row="$(jq -r '.rowCode' <<<"${seat_json}")"
seat_col="$(jq -r '.colCode' <<<"${seat_json}")"
seat_price="$(jq -r '.price' <<<"${seat_json}")"
echo "[smoke] seat ok (id=${seat_id}, category=${seat_category_id})"

# ---------------------------------------------------------------------------
# 3. 观演人（已存在则复用）
# ---------------------------------------------------------------------------
ticket_user_body="$(post_auth /ticketflow/user/ticket/user/list \
  "$(jq -nc --arg userId "${user_id}" '{userId:$userId}')")"
assert_ok "ticket/user/list" "${ticket_user_body}"
ticket_user_id="$(jq -r '.data[0].id // empty' <<<"${ticket_user_body}")"
if [ -z "${ticket_user_id}" ]; then
  id_tail="$(printf '%04d' $((RANDOM % 10000)))"
  id_number="11010119900101${id_tail}"
  ticket_user_body="$(post_auth /ticketflow/user/ticket/user/add \
    "$(jq -nc --arg userId "${user_id}" --arg idNumber "${id_number}" \
      '{userId:$userId,relName:"冒烟观演人",idType:1,idNumber:$idNumber}')")"
  assert_ok "ticket/user/add" "${ticket_user_body}"
  ticket_user_body="$(post_auth /ticketflow/user/ticket/user/list \
    "$(jq -nc --arg userId "${user_id}" '{userId:$userId}')")"
  assert_ok "ticket/user/list(after add)" "${ticket_user_body}"
  ticket_user_id="$(jq -r '.data[0].id // empty' <<<"${ticket_user_body}")"
fi
if [ -z "${ticket_user_id}" ]; then
  echo "[smoke] 观演人创建失败: ${ticket_user_body}" >&2
  exit 1
fi

# ---------------------------------------------------------------------------
# 4. V2 下单 + 异步落单轮询
# ---------------------------------------------------------------------------
request_id="$(uuidgen 2>/dev/null | tr '[:upper:]' '[:lower:]' || openssl rand -hex 16)"
order_create_body="$(jq -nc \
  --arg programId "${PROGRAM_ID}" \
  --arg ticketUserId "${ticket_user_id}" \
  --arg seatId "${seat_id}" \
  --arg categoryId "${seat_category_id}" \
  --arg rowCode "${seat_row}" \
  --arg colCode "${seat_col}" \
  --arg price "${seat_price}" \
  --arg requestId "${request_id}" \
  '{
    programId: ($programId|tonumber),
    ticketUserIdList: [$ticketUserId],
    seatDtoList: [{
      id: ($seatId|tonumber),
      ticketCategoryId: ($categoryId|tonumber),
      rowCode: ($rowCode|tonumber),
      colCode: ($colCode|tonumber),
      price: ($price|tonumber)
    }],
    requestId: $requestId
  }')"
create_body="$(post_auth /ticketflow/program/program/order/create/v2 "${order_create_body}")"
assert_ok "order/create/v2" "${create_body}"
order_number="$(jq -r '.data // empty' <<<"${create_body}")"
if [ -z "${order_number}" ]; then
  echo "[smoke] 下单响应缺少 orderNumber: ${create_body}" >&2
  exit 1
fi

order_ready=0
for _ in $(seq 1 60); do
  cache_body="$(post_auth /ticketflow/order/order/get/cache \
    "$(jq -nc --arg orderNumber "${order_number}" '{orderNumber:$orderNumber}')")"
  if [ "$(jq -r '.code' <<<"${cache_body}")" = "0" ] && [ "$(jq -r '.data // empty' <<<"${cache_body}")" != "" ]; then
    order_ready=1
    break
  fi
  sleep 1
done
if [ "${order_ready}" != "1" ]; then
  echo "[smoke] 异步落单超时 orderNumber=${order_number}" >&2
  exit 1
fi
echo "[smoke] order/get/cache ok"

order_get_body="$(post_auth /ticketflow/order/order/get \
  "$(jq -nc --arg orderNumber "${order_number}" '{orderNumber:$orderNumber}')")"
assert_ok "order/get" "${order_get_body}"
order_status="$(jq -r '.data.orderStatus' <<<"${order_get_body}")"
if [ "${order_status}" != "1" ]; then
  echo "[smoke] 新订单状态不是 NO_PAY(1): ${order_get_body}" >&2
  exit 1
fi

# 支付链路依赖支付宝沙箱，默认不跑；需要时 SMOKE_WITH_PAY=1
if [ "${WITH_PAY}" = "1" ]; then
  pay_body="$(post_auth /ticketflow/order/order/pay "$(jq -nc \
    --arg orderNumber "${order_number}" --arg price "${seat_price}" \
    '{platform:3,orderNumber:$orderNumber,subject:"冒烟下单",price:($price|tonumber),channel:"alipay",payBillType:1}')")"
  assert_ok "order/pay" "${pay_body}"
  pay_check_body="$(post_auth /ticketflow/order/order/pay/check "$(jq -nc \
    --arg orderNumber "${order_number}" '{orderNumber:$orderNumber,payChannelType:1}')")"
  assert_ok "order/pay/check" "${pay_check_body}"
fi

# ---------------------------------------------------------------------------
# 5. 取消 + 列表 + 退出
# ---------------------------------------------------------------------------
cancel_body="$(post_auth /ticketflow/order/order/cancel \
  "$(jq -nc --arg orderNumber "${order_number}" '{orderNumber:$orderNumber}')")"
assert_ok "order/cancel" "${cancel_body}"
if [ "$(jq -r '.data' <<<"${cancel_body}")" != "true" ]; then
  echo "[smoke] 取消订单未返回 true: ${cancel_body}" >&2
  exit 1
fi

order_get_body="$(post_auth /ticketflow/order/order/get \
  "$(jq -nc --arg orderNumber "${order_number}" '{orderNumber:$orderNumber}')")"
assert_ok "order/get(after cancel)" "${order_get_body}"
if [ "$(jq -r '.data.orderStatus' <<<"${order_get_body}")" != "2" ]; then
  echo "[smoke] 取消后订单状态不是 CANCEL(2): ${order_get_body}" >&2
  exit 1
fi

order_body="$(post_auth /ticketflow/order/order/select/list \
  "$(jq -nc --arg userId "${user_id}" '{userId:$userId,page:1,size:10}')")"
assert_ok "order/select/list" "${order_body}"

# logout 在网关的 check.token.paths 里，必须带 token 头；
# 用 post（不带 token）会拿到 120101「token参数为空」，而输出被丢弃，脚本照样打印 all passed。
logout_body="$(post_auth /ticketflow/user/user/logout \
  "$(jq -nc --arg token "${token}" '{token:$token,code:"0001"}')")"
assert_ok "logout" "${logout_body}"

# 登出后原 token 必须立即失效：携带已登出的 token 再查一次订单列表，期望会话失效码（100402/120401/120402）
after_logout="$(post_auth /ticketflow/order/order/select/list \
  "$(jq -nc --arg userId "${user_id}" '{userId:$userId,page:1,size:1}')" 2>/dev/null || true)"
after_logout_code="$(jq -r '.code // empty' <<<"${after_logout}" 2>/dev/null || true)"
case "${after_logout_code}" in
  100402|120401|120402)
    echo "[smoke] logout ok (token 已失效, code=${after_logout_code})"
    ;;
  *)
    echo "[smoke] 登出后旧 token 失效校验异常: ${after_logout}" >&2
    exit 1
    ;;
esac

echo "[smoke] all passed (mobile=${MOBILE}, orderNumber=${order_number})"
