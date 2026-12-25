/**
 * 后端「整型码」字段的前端比较工具
 *
 * 后端大量 VO 用 `Integer` 表示开关/状态（`SeatVo.sellStatus`、`ProgramVo.preSell`、
 * `UserVo.emailStatus` ……），JSON 落到前端是 **number**。但同一份代码里到处
 * 写成 `value === '1'` 这样的严格字符串比较 —— 与响应体的 `code` 字段
 * 是同一类错误（见 src/utils/response.ts 的注释），表现是判定恒假：
 *
 *   座位页：sellStatus 是 Integer 1（未售卖），`1 === '1'` 为 false
 *           → 每个座位都被当成已售、全部 disabled
 *
 * 这些字段在前端类型里声明成 `string | number`（部分接口字段返回字符串），
 * 所以既不能统一转 number 也不能统一转 string，只能两边都归一化后比较。
 */
export function codeEquals(value: unknown, expected: number | string): boolean {
  if (value === null || value === undefined) return false
  return String(value) === String(expected)
}

/** 后端布尔语义（1 是、0 否）的判定，缺省视为「否」 */
export function codeIsOn(value: unknown): boolean {
  return codeEquals(value, 1)
}
