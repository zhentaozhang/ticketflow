/**
 * 选座页数据结构
 *
 * 字段与接口层的 `SeatInfo` 完全一致，只多出三个「渲染态」字段
 * （由 useSeatMap 预计算后写回座位对象）。这里用 extends 合并定义，
 * 避免同一份座位形状在 api.ts 与 seat.ts 各维护一遍。
 */
import type { SeatInfo } from './api'

export interface Seat extends SeatInfo {
  /** 以下为渲染态字段，由 seatVisualState 预计算后写回 */
  visualColor?: string
  visualOpacity?: number
  visualClass?: Record<string, boolean>
}

export interface SeatRow {
  rowCode: string | number
  leftSeats: Seat[]
  centerSeats: Seat[]
  rightSeats: Seat[]
  /** 梯形收窄比例：0 = 第一排（最窄），1 = 最后一排（最宽）。CSS 用 (1 - taper) 换算成左右留白 */
  taper: number
}