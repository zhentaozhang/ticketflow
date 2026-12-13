/**
 * 会话失效判定
 *
 * 只匹配真正表示「当前登录态失效/未登录」的错误码与 reason：
 *   100402 LOGIN_USER_NOT_EXIST  TokenService 查不到登录态
 *   120401 TOKEN_EXPIRE          JWT 过期/无效
 *   120402 USER_NOT_LOGIN        requireUserId() 拿不到网关注入的身份
 *
 * 不能按类别位 `04` 宽泛匹配：同属 04 类的 200401（账号密码错误）、
 * 200402~200404（验证码）、200405（观演人未实名）、100401 以及 HTTP 4xx
 * 都不是会话失效，误判会把普通表单错误弹成「登录状态已过期」。
 */
const SESSION_INVALID_CODES = new Set([100402, 120401, 120402])
const SESSION_INVALID_REASONS = new Set([
  'gateway.session.absent',
  'common.identity.token_expired',
  'common.identity.required',
])

/** 是否为会话失效（需要跳登录） */
export function isSessionInvalidCode(
  code: number | string | null | undefined,
  reason?: string | null,
): boolean {
  if (reason && SESSION_INVALID_REASONS.has(reason)) {
    return true
  }
  if (code === null || code === undefined || code === '') return false
  const numeric = Number(code)
  if (!Number.isInteger(numeric)) return false
  return SESSION_INVALID_CODES.has(numeric)
}
