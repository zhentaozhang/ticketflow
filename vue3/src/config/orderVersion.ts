/**
 * 建单链路版本解析
 *
 * 背景：配置值是字符串 `v1` / `v2`，用 `Number(...) === 4` 判断会得到 NaN，
 * 链路选择静默退化成同步 V1（该链路在高并发下成功率极低）。
 *
 * 这里统一解析语义，并对非法值直接抛错，避免配置错误被静默吞掉、退化成某条链路。
 */
type OrderVersion = 'v1' | 'v2'

const RAW = import.meta.env.VITE_CREATE_ORDER_VERSION

const ORDER_VERSION: OrderVersion = (() => {
  const v = String(RAW ?? '').trim().toLowerCase()
  if (v === 'v2' || v === '4' || v === '2') return 'v2'
  if (v === 'v1' || v === '1' || v === '') return 'v1'
  throw new Error(
    `[config] VITE_CREATE_ORDER_VERSION 配置非法："${String(RAW)}"，只接受 v1 | v2 | 1 | 2 | 4`,
  )
})()

/** 是否使用 V2 异步建单（内存预扣 + 轮询取号） */
export const isAsyncOrder = ORDER_VERSION === 'v2'

/** V2 异步链路的最长等待时间（毫秒），超时后提示用户重试 */
export const ORDER_ASYNC_TIMEOUT = 15000

/** 轮询间隔序列（毫秒），随轮询次数递增，避免下游积压时放大读流量 */
export const ORDER_POLLING_INTERVALS = [300, 400, 600, 1000, 1500, 2000] as const
