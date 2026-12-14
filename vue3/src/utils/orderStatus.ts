/**
 * 订单状态展示与判定。
 *
 * 与后端 com.ticketflow.enums.OrderStatus 严格对齐：
 * 1 NO_PAY 未支付 / 2 CANCEL 已取消 / 3 PAY 已支付 / 4 REFUND 已退单 / 5 REFUNDING 退款中。
 * 2 是「已取消」、4 是「已退单」，不能都写成「交易关闭」—— 4 的语义会丢失。
 */

export type OrderStatus = 1 | 2 | 3 | 4 | 5

export const ORDER_STATUS_TEXT: Record<number, string> = {
  1: '未支付',
  2: '已取消',
  3: '已支付',
  4: '已退单',
  5: '退款中',
}

/** 订单状态对应的 el-tag 类型 */
export const ORDER_STATUS_TAG_TYPE: Record<number, string> = {
  1: 'warning',
  2: 'info',
  3: 'success',
  4: 'info',
  5: 'warning',
}

export function getOrderStatus(orderStatus: OrderStatus | number): string {
  return ORDER_STATUS_TEXT[orderStatus] ?? '未知'
}

/** 仅「未支付」的订单可以继续支付 */
export function isPayableStatus(orderStatus: OrderStatus | number): boolean {
  return Number(orderStatus) === 1
}

/** 已支付：金额已到账，可查看票夹/退款入口（由后续页面决定具体动作） */
export function isPaidStatus(orderStatus: OrderStatus | number): boolean {
  return Number(orderStatus) === 3
}

/** 仅「未支付」的订单可以由用户主动取消 */
export function canCancelStatus(orderStatus: OrderStatus | number): boolean {
  return Number(orderStatus) === 1
}

export function getOrderStatusTagType(orderStatus: OrderStatus | number): string {
  return ORDER_STATUS_TAG_TYPE[orderStatus] ?? 'info'
}

/**
 * 订单列表“下一页是否存在”的轻量探测参数。
 *
 * 后端 OrderQueryService.selectList 按 `offset = (page - 1) * size` 切片：
 * 当前第 p 页每页 S 条，下一页首条的 0-based 偏移量是 `p * S`。
 * 传 `size = 1` 时，`offset = probePage - 1`，因此 `probePage = p * S + 1`。
 * 若误传 `{ page: p + 1, size: 1 }`，后端只会查到 `offset = p`（第 1 页内的旧订单），
 * 导致总条数恰好为 PAGE_SIZE 整数倍时误判有下一页。
 */
export function getNextPageProbeParams(page: number, pageSize: number): { page: number; size: number } {
  const safePage = Math.max(Math.floor(page), 1)
  const safeSize = Math.max(Math.floor(pageSize), 1)
  return { page: safePage * safeSize + 1, size: 1 }
}

/**
 * 解析支付成功页的订单号。
 *
 * 优先级：
 * 1. 路由路径参数 `/order/paySuccess/:orderNumber`（前端轮询跳转）
 * 2. 支付宝同步回流 query 参数 `?out_trade_no=...`（后端 ORDER_PAY_RETURN_URL 指向 `/order/paySuccess`）
 * 3. sessionStorage 兜底（同标签页刷新前的临时记录）
 */
export function resolvePaySuccessOrderNumber(
  routeParam: unknown,
  queryOutTradeNo: unknown,
  sessionOrderNumber?: string | null,
): string {
  const pick = (raw: unknown): string => {
    const val = Array.isArray(raw) ? raw[0] : raw
    return typeof val === 'string' ? val.trim() : ''
  }
  return pick(routeParam) || pick(queryOutTradeNo) || pick(sessionOrderNumber)
}
