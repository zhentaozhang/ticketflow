/**
 * 后端统一响应体的判码工具
 *
 * 后端 `com.ticketflow.common.ApiResponse.code` 是 `Integer`（见
 * ticketflow-common/src/main/java/com/ticketflow/common/ApiResponse.java:78
 * `private Integer code;`），JSON 落到前端是 **number 0**。
 * 但历史代码里同时存在 `code == 0`、`code == '0'`、`String(code) === '0'`、
 * `code === '0'` 四种写法 —— 最后一种永远不成立：
 *
 *   axios 收到 {"code":0,...} → response.code === 0 → 0 === '0' 为 false
 *
 * 座位页就因此把整份座位数据丢掉，页面显示「该场次暂未开放选座」，
 * 而接口其实是成功的。所以判码统一走这里，不再在业务代码里各写各的比较。
 */

/** 后端约定的成功码 */
const SUCCESS_CODE = 0

/**
 * 判断业务响应是否成功
 *
 * 同时接受数字 0 与字符串 '0'：部分网关/旧接口会把 code 序列化成字符串，
 * 而新接口是 Integer，两者都要能过。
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
