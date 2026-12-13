// =============================================================================
// 稳态场景：混合读写（默认 90% 读 / 10% 下单），恒定到达率
//
// 目的：看长时间运行下 p95 是否漂移、GC/连接池是否劣化、是否内存泄漏。
// 用法：
//   k6 run -e RATE=300 -e DUR=10m scripts/loadtest/order.js
//   k6 run -e RATE=50 -e DUR=60s -e LAND=1 scripts/loadtest/order.js   # 额外测落单收敛
//
// LAND=1 时每次下单后会轮询 order/get/cache，记录 order_landed_ms
// —— 只建议在低到达率下开启，否则轮询本身会污染压测数据。
// =============================================================================
import { sleep } from 'k6';
import exec from 'k6/execution';
import { Rate, Trend, Counter } from 'k6/metrics';
import { createOrder, getOrderCached, loginAll, orderBody, readOnce } from './lib/common.js';

const RATE = Number(__ENV.RATE || 100);
const DUR = __ENV.DUR || '5m';
const ORDER_RATIO = Number(__ENV.ORDER_RATIO || 0.1);
const LAND = __ENV.LAND === '1';
const USERS = Number(__ENV.USERS || 200);
const SEAT_OFFSET = Number(__ENV.SEAT_OFFSET || 0);

const bizSuccess = new Rate('biz_success');
const orderLanded = new Trend('order_landed_ms', true);
const bizFail = new Counter('biz_fail');

export const options = {
  scenarios: {
    mixed: {
      executor: 'constant-arrival-rate',
      rate: RATE,
      timeUnit: '1s',
      duration: DUR,
      preAllocatedVUs: Math.max(50, Math.ceil(RATE / 5)),
      maxVUs: Math.max(200, RATE * 2),
    },
  },
  thresholds: {
    biz_success: ['rate>0.99'],
    http_req_duration: ['p(95)<800'],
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

  if (Math.random() > ORDER_RATIO) {
    readOnce(token, seq);
    return;
  }

  const requestId = `${__VU}-${seq}-${Date.now()}`;
  const res = createOrder(token, orderBody(me.userIndex, SEAT_OFFSET + seq, requestId));
  bizSuccess.add(res.ok);
  if (!res.ok) {
    bizFail.add(1, { code: String(res.code) });
    return;
  }

  if (LAND) {
    const started = Date.now();
    let landed = false;
    for (let i = 0; i < 20; i++) { // 最多等 4 秒
      if (getOrderCached(token, res.orderNumber)) {
        landed = true;
        break;
      }
      sleep(0.2);
    }
    if (landed) {
      orderLanded.add(Date.now() - started);
    }
  }
}
