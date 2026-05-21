/**
 * 从 catch 到的未知值里取一条可展示的错误文案。
 *
 * `catch (err: any)` 是项目里剩下最多的 any 来源（register / login 共 4 处）。
 * TS 4.4 起 catch 变量本身就是 unknown，正确做法是收窄而不是标注 any：
 * axios 抛的是 Error（带 message），业务侧有时候 reject 整个响应对象
 * （带 message 字段），还有直接 reject 字符串的情况，这里统一兜住。
 */
export function getErrorMessage(error: unknown, fallback: string): string {
  if (typeof error === 'string' && error) return error
  if (error instanceof Error && error.message) return error.message
  if (error && typeof error === 'object') {
    const message = (error as { message?: unknown }).message
    if (typeof message === 'string' && message) return message
  }
  return fallback
}