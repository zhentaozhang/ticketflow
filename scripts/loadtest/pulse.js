// =============================================================================
// 突刺场景：VU 在 10 秒内冲到峰值，持续 20 秒后回落
//
// 目的：看限流是否生效、排队是否雪崩、回落之后能否恢复（而不是一路超时）。
// 预期：到达率超过网关限流（全局 qps=1000）后应出现 429/业务限流码，
//       而不是大面积超时 —— 那是「保护住了」而不是「挂了」。
//
// 用法：
//   k6 run -e VUS=3000 scripts/loadtest/pulse.js
// =============================================================================
import { sleep } from 'k6';
import exec from 'k6/execution';
import { Rate, Counter } from 'k6/metrics';
import { createOrder, loginAll, orderBody, readOnce } from './lib/common.js';

const VUS = Number(__ENV.VUS || 1000);
const USERS = Number(__ENV.USERS || 300);
// 座位起点：JIT 预热与正式跑必须错开，否则正式跑会撞上预热刚锁的座位
const SEAT_OFFSET = Number(__ENV.SEAT_OFFSET || 0);

const bizSuccess = new Rate('biz_success');
const bizFail = new Counter('biz_fail');

export const options = {
  scenarios: {
    pulse: {
      executor: 'ramping-vus',
      startVUs: 0,
      stages: [
        { duration: '10s', target: VUS },   // 冲上去
        { duration: '20s', target: VUS },   // 顶住
        { duration: '10s', target: 0 },     // 回落
      ],
      gracefulRampDown: '5s',
    },
  },
  thresholds: {
    http_req_duration: ['p(95)<3000'],
  },
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

export function setup() {
  const users = loginAll(USERS);
  console.log(`[setup] 登录成功 ${users.length}/${USERS}`);
  return { users };
}

export default function (data) {
  const me = data.users[(__VU - 1) % data.users.length];
  if (!me) {
    return;
  }
  const token = me.token;
  const seq = exec.scenario.iterationInTest;   // 全局唯一，避免多 VU 抢同一座位

  // 一半读一半写：突刺时读路径也会被打满，比纯下单更接近真实开票场景
  if (seq % 2 === 0) {
    readOnce(token, seq);
  } else {
    const requestId = `${__VU}-${seq}-${Date.now()}`;
    const res = createOrder(token, orderBody(me.userIndex, SEAT_OFFSET + seq, requestId));
    bizSuccess.add(res.ok);
    if (!res.ok) {
      bizFail.add(1, { code: String(res.code) });
    }
  }
  sleep(0.05);
}
