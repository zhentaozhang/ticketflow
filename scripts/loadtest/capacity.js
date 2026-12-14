// =============================================================================
// 容量场景：纯下单，固定到达率，单档跑一次（阶梯由 run.sh 驱动，每档之间重置数据）
//
// 为什么每档单独跑：座位/库存是有限资源，一次跑完 6 档会让后面的档位
// 在「资源已耗尽」的状态下测，数据不可比。每档前 reset 才可比。
//
// 用法：
//   k6 run -e RATE=500 -e DUR=60s scripts/loadtest/capacity.js
//   k6 run -e RATE=1000 -e DUR=30s scripts/loadtest/capacity.js
// =============================================================================
import { Rate, Trend, Counter } from 'k6/metrics';
import exec from 'k6/execution';
import { createOrder, loginAll, orderBody } from './lib/common.js';

const RATE = Number(__ENV.RATE || 100);
const DUR = __ENV.DUR || '60s';
const USERS = Number(__ENV.USERS || 300);
// 座位起点：JIT 预热与正式跑必须错开，否则正式跑会撞上预热刚锁的座位
const SEAT_OFFSET = Number(__ENV.SEAT_OFFSET || 0);

const bizSuccess = new Rate('biz_success');
const bizFail = new Counter('biz_fail');
const createLatency = new Trend('order_create_ms', true);

export const options = {
  // setup() 要并发登录 300 个用户，登录走 BCrypt 是纯 CPU 活：
  // 默认 60s 在慢机器上会直接 "setup() execution timed out"，整轮数据为空。
  setupTimeout: '240s',
  scenarios: {
    capacity: {
      executor: 'constant-arrival-rate',
      rate: RATE,
      timeUnit: '1s',
      duration: DUR,
      preAllocatedVUs: Math.max(50, Math.ceil(RATE / 5)),
      maxVUs: Math.max(300, RATE * 3),
    },
  },
  thresholds: {
    // 只记录不中断：拐点判定在报告里做，不要让 k6 中途退出
    http_req_duration: ['p(95)<2000'],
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
  const requestId = `${__VU}-${exec.scenario.iterationInTest}-${Date.now()}`;
  const started = Date.now();
  const res = createOrder(token, orderBody(me.userIndex, SEAT_OFFSET + exec.scenario.iterationInTest, requestId));
  createLatency.add(Date.now() - started);

  bizSuccess.add(res.ok);
  if (!res.ok) {
    bizFail.add(1, { code: String(res.code) });
  }
}
