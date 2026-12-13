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
