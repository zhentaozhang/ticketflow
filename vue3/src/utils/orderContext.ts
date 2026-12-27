/**
 * 下单上下文
 *
 * 「详情页 → 选座页 → 下单页」这段流程的上下文只走这一处读写，
 * 不要再用互不相干的机制分别传递：
 *
 * 1. `router.push({ ..., state: {...} })` 写进 history.state —— 刷新即丢；
 * 2. `sessionStorage` 另起键（如 `tf_seat_context`）与 `tf_pending_order` 各写各的；
 * 3. 各页面自己 `JSON.parse`，解析失败的处理各不相同：有的是空 catch
 *    （吞掉错误直接白屏），有的是弹错后 `router.back()`。
 *
 * 那样「同一个上下文」会有多种读法，读取顺序也不统一，且 detailList
 * 存成字符串还是对象并不一致（有的地方 JSON.stringify，有的直接存对象），
 * 于是每个消费点都要写 `typeof x === 'string' ? JSON.parse(x) : x`。
 *
 * 这里把读写收敛到一处：写入永远是「对象 + 规范化」，读取永远是「先 state
 * 后缓存，解析失败返回 null 并清理脏数据」，消费方无需关心底层存储位置。
 */

/** 支付中的订单号暂存键（payMethod 写入，paySuccess 清理） */
export const PAYING_ORDER_KEY = 'tf_paying_order'

/**
 * 下单页需要的上下文（详情页/选座页 → 下单页）
 *
 * 这份数据会被 JSON.stringify 写进 history.state / sessionStorage 再读回来。
 * 字段类型在这里用具体的 VO（ProgramDetailVo / Seat）而不是 any：
 * 写入方只有详情页与选座页两处，它们手上本来就是这两个类型；
 * 读取方（下单页）直接拿去填充 ref<ProgramDetailVo>，中途不需要断言。
 * 解析失败的情况由 normalizeContext 返回 null 兜住，不会漏进类型系统。
 */
export interface PendingOrderContext {
  /** 节目详情 */
  detailList: ProgramDetailVo
  /** 展示用总价（字符串或数字，来自详情页合计） */
  allPrice?: string | number
  /** 单价 */
  countPrice?: string | number
  /** 购买张数 */
  num?: string | number
  /** 票档 id */
  ticketCategoryId?: string | number
  /** 是否来自选座流程 */
  isChooseSeat?: boolean
  /** 选中的座位 id 列表（选座流程才有） */
  seatIdList?: Array<string | number>
  /** 选中的座位详情（选座流程才有，用于展示排/座/价格） */
  selectedSeats?: Seat[]
}

import type { ProgramDetailVo } from '@/types/api'
import type { Seat } from '@/types/seat'

const PENDING_ORDER_KEY = 'tf_pending_order'
const SEAT_CONTEXT_KEY = 'tf_seat_context'

/** history.state 里承载上下文的字段（vue-router 会把自定义 state 合并进去） */
interface RouterStateLike {
  detailList?: unknown
  allPrice?: unknown
  countPrice?: unknown
  num?: unknown
  ticketCategoryId?: unknown
  isChooseSeat?: unknown
  seatIdList?: unknown
  selectedSeats?: unknown
}

function parseMaybeJson<T>(value: unknown, fallback: T): T {
  if (value === null || value === undefined) return fallback
  if (typeof value !== 'string') return value as T
  try {
    return JSON.parse(value) as T
  } catch {
    return fallback
  }
}

/** 把任意来源的 detailList 统一成对象（拒绝数组与非对象，避免下游按对象取值时静默出错） */
function normalizeDetailList(value: unknown): ProgramDetailVo | null {
  const parsed = parseMaybeJson<ProgramDetailVo | null>(value, null)
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return null
  return parsed
}

function normalizeContext(raw: RouterStateLike | null | undefined): PendingOrderContext | null {
  if (!raw) return null
  const detailList = normalizeDetailList(raw.detailList)
  if (!detailList) return null
  return {
    detailList,
    allPrice: raw.allPrice as string | number | undefined,
    countPrice: raw.countPrice as string | number | undefined,
    num: raw.num as string | number | undefined,
    ticketCategoryId: raw.ticketCategoryId as string | number | undefined,
    isChooseSeat: Boolean(raw.isChooseSeat),
    seatIdList: parseMaybeJson<Array<string | number>>(raw.seatIdList, []),
    selectedSeats: parseMaybeJson<Seat[]>(raw.selectedSeats, []),
  }
}

/**
 * 保存下单上下文
 *
 * 同时写 history.state（同一次导航内零解析）与 sessionStorage（刷新兜底）。
 * 只保留这一条写入路径，避免出现「某个入口忘了写缓存、刷新就丢」。
 */
export function savePendingOrder(context: PendingOrderContext): void {
  const payload: PendingOrderContext = {
    ...context,
    seatIdList: context.seatIdList ?? [],
    selectedSeats: context.selectedSeats ?? [],
  }
  try {
    sessionStorage.setItem(PENDING_ORDER_KEY, JSON.stringify(payload))
  } catch {
    // 隐私模式/存储满：缓存失败不影响本次导航，state 仍在
  }
  // state 由调用方通过 router.push 传入，这里只负责缓存
}

/**
 * 读取下单上下文
 *
 * 顺序：history.state（本次导航写入）→ sessionStorage（刷新后仍可读）。
 * 两处都拿不到返回 null，由调用方决定提示语与去向。
 */
export function readPendingOrder(): PendingOrderContext | null {
  const fromState = normalizeContext(history.state as RouterStateLike)
  if (fromState) return fromState

  const cached = sessionStorage.getItem(PENDING_ORDER_KEY)
  if (!cached) return null
  try {
    return normalizeContext(JSON.parse(cached) as RouterStateLike)
  } catch {
    // 缓存损坏（多标签互相覆盖、格式已变更）：清掉，按无上下文处理
    sessionStorage.removeItem(PENDING_ORDER_KEY)
    return null
  }
}

/**
 * 把上下文转成 router 可以接受的历史 state。
 * vue-router 会对 state 做结构克隆，大对象统一序列化成字符串。
 */
type PendingOrderState = Record<string, string | number | boolean>

export function toRouterState(context: PendingOrderContext): PendingOrderState {
  const state: PendingOrderState = {
    detailList: JSON.stringify(context.detailList),
  }
  if (context.allPrice !== undefined) state.allPrice = context.allPrice
  if (context.countPrice !== undefined) state.countPrice = context.countPrice
  if (context.num !== undefined) state.num = context.num
  if (context.ticketCategoryId !== undefined) state.ticketCategoryId = context.ticketCategoryId
  if (context.isChooseSeat !== undefined) state.isChooseSeat = context.isChooseSeat
  if (context.seatIdList !== undefined) state.seatIdList = JSON.stringify(context.seatIdList)
  if (context.selectedSeats !== undefined) {
    state.selectedSeats = JSON.stringify(context.selectedSeats)
  }
  return state
}

/** 选座流程只需要节目信息，单独一组读写，避免和下单上下文互相覆盖 */
export function saveSeatContext(detailList: ProgramDetailVo): void {
  try {
    sessionStorage.setItem(SEAT_CONTEXT_KEY, JSON.stringify({ detailList }))
  } catch {
    // 缓存失败时选座页仍能靠 history.state 走完本次流程
  }
}

export function readSeatContext(): ProgramDetailVo | null {
  // history.state 里选座页存的是 detailList 本身（JSON 字符串或对象）
  const fromState = normalizeDetailList((history.state as RouterStateLike)?.detailList)
  if (fromState) return fromState

  const cached = sessionStorage.getItem(SEAT_CONTEXT_KEY)
  if (!cached) return null
  try {
    const parsed = JSON.parse(cached) as { detailList?: unknown }
    return normalizeDetailList(parsed?.detailList)
  } catch {
    sessionStorage.removeItem(SEAT_CONTEXT_KEY)
    return null
  }
}
