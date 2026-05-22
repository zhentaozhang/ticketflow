/**
 * 把后端下发的「可选整数」归一成正整数。
 *
 * 限购张数（perOrderLimitPurchaseCount）在详情页与选座页都要解析一次，
 * 原来两处各写一遍 `Number(value)` + `Number.isFinite` + 兜底，
 * 一旦兜底值或判定条件改动就要同步两处。
 */
export function toPositiveInt(value: unknown, fallback: number): number {
  const n = Number(value)
  return Number.isFinite(n) && n > 0 ? n : fallback
}