/**
 * 建单链路常量。
 *
 * V1 同步建单已下线（网关封禁 + 策略 Bean 默认不注册），前端只保留 V2 异步链路，
 * 不再读取 VITE_CREATE_ORDER_VERSION：这个开关一旦配成 v1 只会 404，是坏开关。
 */

/** V2 异步链路的最长等待时间（毫秒），超时后提示用户重试 */
export const ORDER_ASYNC_TIMEOUT = 15000

/** 轮询间隔序列（毫秒），随轮询次数递增，避免下游积压时放大读流量 */
export const ORDER_POLLING_INTERVALS = [300, 400, 600, 1000, 1500, 2000] as const
