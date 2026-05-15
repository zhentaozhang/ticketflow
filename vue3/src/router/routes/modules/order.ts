import type { RouteRecordRaw } from 'vue-router'

export const orderRoutes: RouteRecordRaw[] = [
  {
    path: '/order/index',
    alias: ['/order', '/order/'],
    name: 'orderIndex',
    component: () => import('@/views/order/index.vue'),
    meta: { requiresAuth: true, title: '确认订单' },
  },
  {
    // 订单号放进路径：支付成功回流、刷新、分享都能直接定位到同一笔订单。
    // 不要靠 history.state + localStorage 传订单号：前者刷新即丢，
    // 后者会把订单号长期留在本地并在多标签页之间串号。
    path: '/order/payMethod/:orderNumber?',
    name: 'PayMethod',
    component: () => import('@/views/order/payMethod.vue'),
    meta: { requiresAuth: true, title: '支付订单' },
  },
  {
    path: '/order/paySuccess/:orderNumber?',
    name: 'PaySuccess',
    component: () => import('@/views/order/paySuccess.vue'),
    meta: { requiresAuth: true, title: '支付成功' },
  },
  {
    path: '/order/buyTicketUser',
    name: 'BuyTicketUser',
    component: () => import('@/views/order/buyTicketUser.vue'),
    meta: { requiresAuth: true, title: '新增观演人' },
  },
  {
    path: '/order/seatSelect',
    name: 'SeatSelect',
    component: () => import('@/views/order/seatSelect.vue'),
    meta: { requiresAuth: true, title: '选择座位' },
  },
]
