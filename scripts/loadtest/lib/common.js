// =============================================================================
// 压测公共库：登录、座位映射、下单报文
//
// 关键事实（来自代码，不是猜的）：
//   1. 网关鉴权用请求头 `token`（不是 Authorization），值来自 /user/user/login 的 data.token；
//   2. 登录必须带 captchaId，由 /user/user/captcha/check/need 发放
//      （ALWAYS_VERIFY_CAPTCHA=0 时 verifyCaptcha=false，但 captchaId 仍然要传）；
//   3. 网关会校验 Redis 会话签名，所以**必须真登录**，不能自己造 JWT；
//   4. 不选座下单同样会真实占座（服务端自动匹配相邻座位），座位池就是硬上限。
//
// 环境变量：
//   BASE_URL   默认 http://localhost:6085
//   USERS      setup 阶段登录的用户数，默认 300（最大 1200）
// =============================================================================
import http from 'k6/http';
import { sleep } from 'k6';
import { check } from 'k6';

export const BASE = __ENV.BASE_URL || 'http://localhost:6085';

// 压测节目与票档（见 scripts/loadtest/sql/seed_capacity.sql）
export const PROGRAM_ID = 100000;
export const CATEGORY_ID = 100002;   // 大库存票档：30 万
export const SEAT_ID_BASE = 1000230001; // 扩容座位起始 id
export const SEAT_TOTAL = 260000;       // 座位总数（扩容 260,000：20 万 + 为 400 rps×10m 追加 6 万）
export const SEAT_PRICE = 100.00;

// 用户池：实测库内 300 个，id / mobile / 观演人 id 三者同步步进 4
//   800000000000000000 + 4i  ↔  19900000000 + 4i  ↔  820000000000000000 + 4i
export const USER_MOBILE_BASE = 19900000000;
export const USER_PASSWORD = 'Loadtest123!';
export const TICKET_USER_BASE = 820000000000000000;
export const USER_STRIDE = 4;
export const USER_POOL_SIZE = 300;

const JSON_HEADERS = { 'Content-Type': 'application/json' };

/** 第 i 个用户（0 基） */
export function userOf(i) {
  const k = i * USER_STRIDE;
  return {
    mobile: String(USER_MOBILE_BASE + k),
    // 19 位观演人 id 超过 Number.MAX_SAFE_INTEGER，必须用 BigInt 计算后转字符串，
    // 否则 820000000000000004 会被舍入成 ...000，服务端按 id 查不到 → 「此购票人不存在」
    ticketUserId: (BigInt(TICKET_USER_BASE) + BigInt(k)).toString(),
  };
}

/**
 * 座位映射：与 seed_capacity.sql 的生成规则一致（每行 100 座）
 *   idx -> id = SEAT_ID_BASE + idx, row = idx/100+1, col = idx%100+1
 */
export function seatOf(idx) {
  const i = idx % SEAT_TOTAL;
  return {
    id: SEAT_ID_BASE + i,
    rowCode: Math.floor(i / 100) + 1,
    colCode: (i % 100) + 1,
  };
}

/** 取一枚验证码 id */
function newCaptchaId() {
  const res = http.post(`${BASE}/ticketflow/user/user/captcha/check/need`, '{}', {
    headers: JSON_HEADERS,
    tags: { name: 'captcha' },
  });
  try {
    return res.json('data.captchaId');
  } catch (e) {
    return null;
  }
}

/** 登录一个用户，返回 token；失败返回 null */
export function login(userIndex) {
  const u = userOf(userIndex);
  const captchaId = newCaptchaId();
  if (!captchaId) {
    return null;
  }
  const res = http.post(
    `${BASE}/ticketflow/user/user/login`,
    JSON.stringify({ mobile: u.mobile, password: USER_PASSWORD, code: '0001', captchaId }),
    { headers: JSON_HEADERS, tags: { name: 'login' } },
  );
  let token = null;
  try {
    token = res.json('data.token');
  } catch (e) {
    return null;
  }
  return token || null;
}

/**
 * setup 阶段批量登录：每批 50 个并发，只返回**成功**的 {userIndex, token}。
 *
 * 关键：必须把 userIndex 和 token 绑在一起返回。
 * 之前只返回 token 数组、用 (__VU-1) % tokens.length 取 token、
 * 却用 (__VU-1) % USERS 取观演人 —— 一旦有登录失败（tokens.length < USERS），
 * 两者就会错位，拿 A 的 token 配 B 的观演人下单，报「此购票人不存在」。
 * 那不是系统瓶颈，是脚本 bug。
 *
 * 批间 sleep 0.3s：网关对 /ticketflow/user/ 的路由限流是 300 qps，
 * 300 个用户一次冲过去会有一批登录被 429。
 */
export function loginAll(count) {
  const users = [];
  const CHUNK = 50;
  for (let start = 0; start < count; start += CHUNK) {
    const end = Math.min(start + CHUNK, count);
    const reqs = [];
    for (let i = start; i < end; i++) {
      const captchaId = newCaptchaId();
      const u = userOf(i);
      if (captchaId) {
        reqs.push({
          method: 'POST',
          url: `${BASE}/ticketflow/user/user/login`,
          body: JSON.stringify({ mobile: u.mobile, password: USER_PASSWORD, code: '0001', captchaId }),
          params: { headers: JSON_HEADERS, tags: { name: 'login' } },
        });
      } else {
        reqs.push(null);
      }
    }
    const valid = reqs.filter((r) => r !== null);
    const resps = valid.length ? http.batch(valid) : [];
    let k = 0;
    for (let i = start; i < end; i++) {
      if (reqs[i - start] === null) {
        continue;
      }
      let t = null;
      try {
        t = resps[k++].json('data.token');
      } catch (e) {
        t = null;
      }
      if (t) {
        users.push({ userIndex: i, token: t });
      }
    }
    sleep(0.3);
  }
  return users;
}

/** 选座下单报文（V2） */
export function orderBody(userIndex, seatIdx, requestId) {
  const seat = seatOf(seatIdx);
  return {
    programId: PROGRAM_ID,
    // 19 位 id 必须用字符串传：超过 Number.MAX_SAFE_INTEGER，JS 会舍入成 ...000
    ticketUserIdList: [userOf(userIndex).ticketUserId],
    seatDtoList: [{
      id: seat.id,
      ticketCategoryId: CATEGORY_ID,
      rowCode: seat.rowCode,
      colCode: seat.colCode,
      price: SEAT_PRICE,
    }],
    requestId,
  };
}

/** 统一的下单调用：返回 {ok, code, orderNumber} */
export function createOrder(token, body) {
  const res = http.post(`${BASE}/ticketflow/program/program/order/create/v2`, JSON.stringify(body), {
    headers: { ...JSON_HEADERS, token },
    tags: { name: 'order_create' },
  });
  let code = -1;
  let orderNumber = null;
  try {
    code = res.json('code');
    orderNumber = res.json('data');
  } catch (e) {
    // 非 JSON 响应（如 502）走这里
  }
  return { ok: res.status === 200 && code === 0 && !!orderNumber, code, orderNumber, status: res.status };
}

/** 查询订单（异步落单后确认是否可查） */
export function getOrderCached(token, orderNumber) {
  const res = http.post(
    `${BASE}/ticketflow/order/order/get/cache`,
    JSON.stringify({ orderNumber }),
    { headers: { ...JSON_HEADERS, token }, tags: { name: 'order_get' } },
  );
  try {
    return res.json('code') === 0;
  } catch (e) {
    return false;
  }
}

/** 读路径：节目详情 + 座位图 */
export function readOnce(token, iteration) {
  const detail = http.post(
    `${BASE}/ticketflow/program/program/detail`,
    JSON.stringify({ id: PROGRAM_ID }),
    { headers: { ...JSON_HEADERS, token }, tags: { name: 'program_detail' } },
  );
  check(detail, { 'detail 200': (r) => r.status === 200 });
  // 座位图按票档取，避免一次拉 22 万座位
  http.post(
    `${BASE}/ticketflow/program/seat/relate/info`,
    JSON.stringify({ programId: PROGRAM_ID, ticketCategoryId: CATEGORY_ID }),
    { headers: { ...JSON_HEADERS, token }, tags: { name: 'seat_info' } },
  );
}
