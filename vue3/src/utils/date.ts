/**
 * 日期展示格式化。
 *
 * 后端 VO 的时间字段普遍是可选的，所以入参统一放宽到 DateInput，
 * 解析不出来时返回空串，由调用方决定怎么兜底。
 */

const WEEKDAY_LABELS = ['星期日', '星期一', '星期二', '星期三', '星期四', '星期五', '星期六'] as const

/** 可被 Date 解析的输入：字符串、时间戳、Date 对象 */
export type DateInput = string | number | Date | undefined

function pad2(value: number): string {
  return value.toString().padStart(2, '0')
}

/**
 * 转 yyyy-MM-dd
 *
 * 原签名是 `getCurrentDate(dateStr: string)`，但唯一调用方传的是
 * el-date-picker 给的 Date 对象，靠 `new Date(dateObj)` 侥幸能用。
 * 这里把入参类型放宽到 DateInput，返回值语义不变。
 */
export function getCurrentDate(value: DateInput): string {
  if (value === undefined) return ''
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return ''
  return `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())}`
}

/**
 * 带星期的展示格式：`2026.11.25  星期三 19:30`
 *
 * `week` 由后端单独下发（showWeekTime），没下发时用本地推算，
 * 避免出现「2026.11.25   19:30」这种中间两个空格、星期是空的怪样子。
 */
export function formatDateWithWeekday(value: DateInput, week?: string): string {
  if (value === undefined || value === '') return ''
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return ''
  const weekday = week || WEEKDAY_LABELS[date.getDay()]
  return `${date.getFullYear()}.${pad2(date.getMonth() + 1)}.${pad2(date.getDate())}  ${weekday} ${pad2(date.getHours())}:${pad2(date.getMinutes())}`
}