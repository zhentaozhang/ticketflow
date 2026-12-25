import http from 'k6/http';
import { sleep } from 'k6';

export const options = {
  duration: __ENV.DURATION || '5m',
  vus: Number(__ENV.VUS || 50),
};

const BASE = __ENV.BASE_URL || 'http://127.0.0.1:6085';
const TOKEN = __ENV.TOKEN || '';

function headers() {
  const h = { 'Content-Type': 'application/json' };
  if (TOKEN) h['token'] = TOKEN;
  return h;
}

export default function () {
  const programId = Number(__ENV.PROGRAM_ID || 4);
  const categoryId = Number(__ENV.TICKET_CATEGORY_ID || 6);
  // 混合负载：试探下单 + 支付/取消/退票端点（未登录时由网关拒绝，用于容量与混沌稳态）
  http.post(`${BASE}/ticketflow/program/program/order/create/v2`,
    JSON.stringify({ programId, ticketCategoryId: categoryId, ticketCount: 1 }),
    { headers: headers(), tags: { api: 'create' } });
  if (Math.random() < 0.6) {
    http.post(`${BASE}/ticketflow/order/order/select/list`,
      JSON.stringify({ pageNumber: 1, pageSize: 10 }),
      { headers: headers(), tags: { api: 'order_list' } });
  } else {
    http.post(`${BASE}/ticketflow/order/order/cancel`,
      JSON.stringify({ orderNumber: 0 }),
      { headers: headers(), tags: { api: 'cancel' } });
  }
  sleep(0.05);
}
