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
 * 解析后端时间。
 *
 * 后端常用 `yyyy-MM-dd HH:mm:ss`，这个格式不是 ECMAScript 标准格式：
 * Chrome 能解析，Safari 会直接返回 Invalid Date（详情页/列表页时间全空）。
 * 先把首个空格换成 T，得到 Safari 也能解析的本地时间格式。
 */
function parseDate(value: DateInput): Date | null {
  if (value === undefined || value === '') return null
  if (value instanceof Date) {
    return Number.isNaN(value.getTime()) ? null : value
  }
  if (typeof value === 'number') {
    const date = new Date(value)
    return Number.isNaN(date.getTime()) ? null : date
  }
  const normalized = value.trim().replace(' ', 'T')
  if (!normalized) return null
  const date = new Date(normalized)
  return Number.isNaN(date.getTime()) ? null : date
}

/**
 * 转 yyyy-MM-dd
 *
 * 原签名是 `getCurrentDate(dateStr: string)`，但唯一调用方传的是
 * el-date-picker 给的 Date 对象，靠 `new Date(dateObj)` 侥幸能用。
 * 这里把入参类型放宽到 DateInput，返回值语义不变。
 */
export function getCurrentDate(value: DateInput): string {
  const date = parseDate(value)
  if (!date) return ''
  return `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())}`
}

/**
 * 带星期的展示格式：`2026.11.25  星期三 19:30`
 *
 * `week` 由后端单独下发（showWeekTime），没下发时用本地推算，
 * 避免出现「2026.11.25   19:30」这种中间两个空格、星期是空的怪样子。
 */
export function formatDateWithWeekday(value: DateInput, week?: string): string {
  const date = parseDate(value)
  if (!date) return ''
  const weekday = week || WEEKDAY_LABELS[date.getDay()]
  return `${date.getFullYear()}.${pad2(date.getMonth() + 1)}.${pad2(date.getDate())}  ${weekday} ${pad2(date.getHours())}:${pad2(date.getMinutes())}`
}
