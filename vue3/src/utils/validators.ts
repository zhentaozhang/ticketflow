/**
 * 表单校验规则统一出口
 *
 * 手机号 / 邮箱 / 密码规则只在这里定义，页面里不要再内联：
 * - views/register.vue 的 mobile validator 与 password pattern
 * - views/accountSettings/components/email.vue 的 pattern
 * - views/accountSettings/components/mobile.vue 的 validatePhone
 *
 * 多处各写一份必然规则漂移（典型是邮箱正则写成字面反斜杠，多级域名全拒）。
 */

/** 中国大陆手机号：1 开头，第二位 3-9，共 11 位 */
export const PHONE_PATTERN = /^1[3-9]\d{9}$/

/**
 * 邮箱：本地段允许字母数字与 . _ % + -，
 * 域名允许多级（如 mail.co.uk / sub.domain.com），TLD 至少 2 位字母。
 */
export const EMAIL_PATTERN = /^[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}$/

/** 密码长度下限 */
const PASSWORD_MIN_LENGTH = 6
/** 密码长度上限 */
const PASSWORD_MAX_LENGTH = 20

export function isPhoneNumber(value: string | null | undefined): boolean {
  return PHONE_PATTERN.test(String(value ?? '').trim())
}

export function isEmailAddress(value: string | null | undefined): boolean {
  return EMAIL_PATTERN.test(String(value ?? '').trim())
}

/**
 * 密码强度：6-20 位，不含中文与空白，
 * 且必须在「字母 / 数字 / 符号」中至少命中两类。
 */
export function isStrongPassword(value: string | null | undefined): boolean {
  const v = String(value ?? '')
  if (!v) return false
  if (v.length < PASSWORD_MIN_LENGTH || v.length > PASSWORD_MAX_LENGTH) return false
  // 中文与空白一律不允许
  if (/[\u4e00-\u9fa5\s]/.test(v)) return false
  const classes = [/[A-Za-z]/, /\d/, /[^A-Za-z0-9]/].filter((re) => re.test(v)).length
  return classes >= 2
}

/** 密码强度的可读提示，供表单校验复用 */
export const PASSWORD_RULE_MESSAGE = `密码需 ${PASSWORD_MIN_LENGTH}-${PASSWORD_MAX_LENGTH} 位，且包含字母、数字、符号中的至少两类`

/**
 * 身份证号：18 位（末位可为 X/x）。
 * 只做格式校验，不校验校验位 —— 后端会做真实性校验。
 */
export const ID_CARD_PATTERN = /^\d{17}[\dXx]$/
