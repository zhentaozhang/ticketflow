/**
 * 后端统一响应体的判码工具
 *
 * 后端 `com.ticketflow.common.ApiResponse.code` 是 `Integer`（见
 * ticketflow-common/src/main/java/com/ticketflow/common/ApiResponse.java:78
 * `private Integer code;`），JSON 落到前端是 **number 0**。
 * 业务代码里出现过 `code == 0`、`code == '0'`、`String(code) === '0'`、
 * `code === '0'` 多种写法 —— 最后一种永远不成立：
 *
 *   axios 收到 {"code":0,...} → response.code === 0 → 0 === '0' 为 false
 *
 * 写成 `code === '0'` 会把整份座位数据丢掉、页面显示「该场次暂未开放选座」，
 * 而接口其实是成功的。判码统一走这里，业务代码不要各写各的比较。
 */

/** 后端约定的成功码 */
const SUCCESS_CODE = 0

/**
 * 判断业务响应是否成功
 *
 * 同时接受数字 0 与字符串 '0'：部分网关/接口会把 code 序列化成字符串，
 * 而多数接口返回 Integer，两者都要能过。
 */
export function isSuccessCode(code: number | string | null | undefined): boolean {
  if (code === null || code === undefined) return false
  return String(code) === String(SUCCESS_CODE)
}

/** 从响应对象直接判成功（兼容 response 为 null 的情况） */
export function isSuccessResponse(
  response: { code?: number | string } | null | undefined,
): boolean {
  return !!response && isSuccessCode(response.code)
}
