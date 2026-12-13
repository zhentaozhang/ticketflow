// =============================================================================
// 只读基线：节目详情 + 座位图
//
// 目的：单独测「纯读」能力，排除下单写路径干扰。
// 用法：
//   k6 run -e VUS=50 -e DUR=3m scripts/loadtest/read.js
// =============================================================================
import { sleep } from 'k6';
import { loginAll, readOnce } from './lib/common.js';

const VUS = Number(__ENV.VUS || 50);
const DUR = __ENV.DUR || '3m';
const USERS = Number(__ENV.USERS || Math.min(VUS, 300));

export const options = {
  scenarios: {
    read: {
      executor: 'constant-vus',
      vus: VUS,
      duration: DUR,
    },
  },
  thresholds: {
    // 只记录不中断：压测要拿到完整曲线，失败率由报告体现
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
  readOnce(token, __ITER);
  sleep(0.1);
}
