import request from '@/utils/request'
import type {
  OrderDetailVo,
  OrderListItemVo,
  OrderPayCheckVo,
  RefundApplyVo,
  TicketVo,
} from '@/types/api'

/** 异步建单（V2）：内存预扣 + 排队出票，返回 orderNumber 供轮询 */
export function orderCreateV2Api(data: Record<string, unknown>) {
  return request<string>({
    url: '/ticketflow/program/program/order/create/v2',
    // 网关 AdmissionPassFilter 通过 query 取 programId 校验通行证归属节目，避免跨节目复用
    params: { programId: data.programId },
    method: 'post',
    data: data
  })
}

/**
 * 订单列表
 *
 * 后端 OrderListDto 有 page / size 两个可选字段，且 OrderService.selectList
 * 强制分页（默认 20、上限 50）。不传就是「永远只拿最新 20 条」。
 */
export function getOrderListApi(data: {
  userId: string | number
  page?: number
  size?: number
}) {
  return request<OrderListItemVo[]>({
    url: '/ticketflow/order/order/select/list',
    method: 'post',
    data: data
  })
}

export function cancelOrderApi(data: { orderNumber: string }) {
  return request<unknown>({
    url: '/ticketflow/order/order/cancel',
    method: 'post',
    data: data
  })
}

export function getOrderDetailApi(data: { orderNumber: string }) {
  return request<OrderDetailVo>({
    url: '/ticketflow/order/order/get',
    method: 'post',
    data: data
  })
}

/** 查询异步建单结果（排队中返回 data 为 null） */
export function getOrderCacheApi(data: { orderNumber: string }) {
  return request<string | null>({
    url: '/ticketflow/order/order/get/cache',
    method: 'post',
    data: data
  })
}

/** 订单支付：返回支付宝表单 HTML 字符串 */
export function orderPayApi(params: {
  platform: number
  orderNumber: string
  subject: string
  price: string | number
  channel: string
  payBillType: number
}) {
  return request<string>({
    url: '/ticketflow/order/order/pay',
    method: 'post',
    data: params
  })
}

/** 检查订单支付状态（payMethod 页轮询） */
export function payCheckApi(params: { orderNumber: string; payChannelType: number }) {
  return request<OrderPayCheckVo>({
    url: '/ticketflow/order/order/pay/check',
    method: 'post',
    data: params
  })
}

/** 查询订单电子票列表 */
export function getOrderTicketListApi(params: { orderNumber: string | number }) {
  return request<TicketVo[]>({
    url: '/ticketflow/order/order/ticket/list',
    method: 'post',
    data: params
  })
}

/** 提交退票申请 */
export function applyOrderRefundApi(params: { orderNumber: string | number; reason?: string }) {
  return request<RefundApplyVo>({
    url: '/ticketflow/order/order/refund/apply',
    method: 'post',
    data: params
  })
}

/** 查询当前用户的退票申请列表（后端无需请求体，按登录态返回全部记录） */
export function getOrderRefundListApi() {
  return request<RefundApplyVo[]>({
    url: '/ticketflow/order/order/refund/list',
    method: 'post',
  })
}
