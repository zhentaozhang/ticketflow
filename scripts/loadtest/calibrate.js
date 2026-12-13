// =============================================================================
// 压测机自身上限标定
//
// 为什么要先做这一步：k6 和被测系统跑在同一台机器上。
// 如果生成器自己在 X rps 就压不动了，那么后面所有超过 X 的数字都是假的
// （你测到的是 k6 的瓶颈，不是服务端的）。
//
// 用法：
//   k6 run -e RATE=2000 -e DUR=30s scripts/loadtest/calibrate.js
//   —— 打的是网关健康检查，业务逻辑几乎为零，能跑多高就是生成器上限。
// =============================================================================
import http from 'k6/http';
import { Rate } from 'k6/metrics';

const RATE = Number(__ENV.RATE || 1000);
const DUR = __ENV.DUR || '30s';
const BASE = __ENV.BASE_URL || 'http://localhost:6085';

const okRate = new Rate('gen_ok');

export const options = {
  scenarios: {
    gen: {
      executor: 'constant-arrival-rate',
      rate: RATE,
      timeUnit: '1s',
      duration: DUR,
      preAllocatedVUs: Math.max(50, Math.ceil(RATE / 10)),
      maxVUs: Math.max(200, RATE * 2),
    },
  },
  thresholds: {
    http_req_duration: ['p(95)<200'],
    gen_ok: ['rate>0.999'],
  },
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

export default function () {
  const res = http.get(`${BASE}/actuator/health`, { tags: { name: 'health' } });
  okRate.add(res.status === 200);
}
