import { computed, ref } from 'vue'
import type { Seat, SeatRow } from '@/types/seat'
import { codeEquals } from '@/utils/code'

/**
 * 可售座位状态值
 *
 * 后端 `SeatVo.sellStatus` 是 `Integer`（1未售卖 2锁定 3已售卖，见
 * ticketflow-common/src/main/java/com/ticketflow/enums/SellStatus.java），
 * JSON 落到前端是 **number**。所以这里存数字，比较一律走 codeEquals，
 * 不再用 `=== '1'`（`1 === '1'` 为 false，会让每个座位都被判成已售）。
 */
export const SEAT_STATUS_AVAILABLE = 1
/** 每笔订单最多可选座位数的兜底值（真实上限由节目详情接口下发） */
export const DEFAULT_MAX_SEATS = 6

/** 价位键归一化：后端 priceList 常为 "199.00"，而 seat.price 可能是数字 199，统一转成两位小数字符串 */
export function normalizePriceKey(price: string | number): string {
  const text = String(price ?? '').trim()
  if (!text) return ''
  const numeric = Number(text)
  return Number.isFinite(numeric) ? numeric.toFixed(2) : text
}

/** 价位色板：高辨识度现代中明度色板，亮/暗主题均清晰可辨 */
const PRICE_PALETTE = [
  '#10B981', '#F59E0B', '#3B82F6', '#8B5CF6',
  '#EC4899', '#06B6D4', '#84CC16', '#F97316',
]

export interface SeatMapSource {
  priceList: Array<string | number>
  seatVoMap: Record<string, Seat[]>
}

/**
 * 座位图布局与选择状态
 *
 * 纯计算逻辑，组件只负责渲染。
 *
 * 关键点：
 * 1. 座位数据全量返回，不做 slice 裁剪 —— 按 minRatio 的梯形比例裁掉前排
 *    两侧座位会让用户看不到也点不到，前台凭空丢掉可售库存。
 * 2. 视觉状态（颜色/透明度/类名）一次算完写回座位对象 ——
 *    在模板里逐座位调用多个普通函数、各自 selectedSeats.some() 线性查找，
 *    总复杂度会是 O(座位数²)。
 * 3. 价位染色用 Map 预建，避免每个座位一次 findIndex。
 */
export function useSeatMap(
  source: () => SeatMapSource,
  /** 每笔订单最多可选座位数，由节目详情的 perOrderLimitPurchaseCount 决定 */
  maxSeats: () => number = () => DEFAULT_MAX_SEATS,
) {
  const selectedSeats = ref<Seat[]>([])
  const selectedPrice = ref<string | number>('')

  /** 价位按数值升序排列，避免字符串字典序把 "1280.00" 排在 "380.00" 前面 */
  const sortedPriceList = computed<Array<string | number>>(() =>
    [...source().priceList].sort((a, b) => Number(a) - Number(b)),
  )

  /** 价格 → 颜色，避免每个座位都做一次 findIndex */
  const priceColorMap = computed(() => {
    const map = new Map<string, string>()
    sortedPriceList.value.forEach((price, index) => {
      map.set(normalizePriceKey(price), PRICE_PALETTE[index % PRICE_PALETTE.length])
    })
    return map
  })

  function colorOf(price: string | number): string {
    return priceColorMap.value.get(normalizePriceKey(price)) || '#ccc'
  }

  /** 已选座位 id 集合，供 O(1) 判定与视觉计算复用 */
  const selectedIdSet = computed(() => new Set(selectedSeats.value.map((seat) => String(seat.id))))

  /** 座位视觉状态预计算：一次性算好，模板只查表 */
  const seatVisualState = computed(() => {
    const state = new Map<
      string,
      { color: string; opacity: number; className: Record<string, boolean> }
    >()
    const selectedIds = selectedIdSet.value
    const priceFilter = selectedPrice.value

    Object.values(source().seatVoMap).forEach((seats) => {
      seats.forEach((seat) => {
        const key = String(seat.id)
        const isSelected = selectedIds.has(key)
        const isAvailable = codeEquals(seat.sellStatus, SEAT_STATUS_AVAILABLE)

        let color: string
        if (isSelected) {
          color = 'var(--tf-primary)'
        } else if (!isAvailable) {
          color = 'var(--tf-seat-sold)'
        } else {
          color = colorOf(seat.price)
        }

        let opacity = 1
        if (!isSelected && isAvailable) {
          if (priceFilter === '') {
            opacity = 0.92
          } else {
            opacity = normalizePriceKey(seat.price) === normalizePriceKey(priceFilter) ? 1 : 0.22
          }
        }

        state.set(key, {
          color,
          opacity,
          className: {
            'seat-available': isAvailable,
            'seat-sold': !isAvailable,
            'seat-selected': isSelected,
          },
        })
      })
    })
    return state
  })

  /** 按行聚合座位并分区，全量返回，梯形交给 CSS */
  const rows = computed<SeatRow[]>(() => {
    const rowMap = new Map<string, Seat[]>()
    Object.values(source().seatVoMap).forEach((seats) => {
      seats.forEach((seat) => {
        const key = String(seat.rowCode)
        if (!rowMap.has(key)) rowMap.set(key, [])
        rowMap.get(key)!.push(seat)
      })
    })

    const visualState = seatVisualState.value
    const sortedRows = [...rowMap.entries()].sort((a, b) => Number(a[0]) - Number(b[0]))
    const totalRows = sortedRows.length

    return sortedRows.map(([rowCode, seats], rowIndex) => {
      const sorted = [...seats].sort((a, b) => Number(a.colCode) - Number(b.colCode))

      const decorated = sorted.map((seat) => {
        const visual = visualState.get(String(seat.id))
        return {
          ...seat,
          visualColor: visual?.color,
          visualOpacity: visual?.opacity,
          visualClass: visual?.className,
        }
      })

      // 分区只影响布局分组，不丢弃任何座位
      const total = decorated.length
      const sideCount = total < 6 ? 0 : Math.max(Math.floor(total * 0.18), 2)

      return {
        rowCode,
        leftSeats: sideCount ? decorated.slice(0, sideCount) : [],
        centerSeats: sideCount ? decorated.slice(sideCount, total - sideCount) : decorated,
        rightSeats: sideCount ? decorated.slice(total - sideCount) : [],
        // 前排收窄、后排张开，用 CSS 变量表达梯形，范围 0 → 1
        taper: totalRows > 1 ? rowIndex / (totalRows - 1) : 1,
      }
    })
  })

  const totalPrice = computed(() =>
    selectedSeats.value.reduce((sum, seat) => sum + Number(seat.price), 0),
  )

  /**
   * 切换座位选中态
   *
   * 返回 'sold'（已售出）/ 'limit'（超出上限）/ 'ok'，由调用方决定提示文案，
   * 便于把「提示」这件事留在 UI 层而不是塞进纯逻辑里。
   */
  function toggleSeat(seat: Seat): 'sold' | 'limit' | 'ok' {
    if (!codeEquals(seat.sellStatus, SEAT_STATUS_AVAILABLE)) return 'sold'

    const isSelected = selectedIdSet.value.has(String(seat.id))
    if (isSelected) {
      selectedSeats.value = selectedSeats.value.filter((s) => String(s.id) !== String(seat.id))
      return 'ok'
    }
    if (selectedSeats.value.length >= maxSeats()) return 'limit'
    selectedSeats.value = [...selectedSeats.value, seat]
    return 'ok'
  }

  function removeSeat(seat: Seat): void {
    selectedSeats.value = selectedSeats.value.filter((s) => String(s.id) !== String(seat.id))
  }

  function clearSelection(): void {
    selectedSeats.value = []
  }

  return {
    selectedSeats,
    selectedPrice,
    sortedPriceList,
    colorOf,
    rows,
    totalPrice,
    toggleSeat,
    removeSeat,
    clearSelection,
  }
}
