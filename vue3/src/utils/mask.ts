/**
 * 敏感信息脱敏。
 */

/**
 * 证件号码脱敏（18位身份证脱敏为前6后4，其余留空或短文本安全处理）
 * 例：110101199003072345 -> 110101********2345
 */
export function maskIdNumber(id: string | null | undefined): string {
  if (!id) return ''
  const str = String(id).trim()
  if (str.length >= 15) {
    return str.replace(/^(.{6})(?:\w+)(.{4})$/, '$1********$2')
  }
  if (str.length >= 8) {
    return str.replace(/^(.{2})(?:\w+)(.{2})$/, '$1****$2')
  }
  return str
}

/**
 * 手机号脱敏（前3后4）
 * 例：13812345678 -> 138****5678
 */
export function maskMobile(mobile: string | null | undefined): string {
  if (!mobile) return ''
  const str = String(mobile).trim()
  if (str.length === 11) {
    return str.replace(/^(\d{3})\d{4}(\d{4})$/, '$1****$2')
  }
  if (str.length >= 7) {
    return str.replace(/^(\d{3})\d+(.{2})$/, '$1****$2')
  }
  return str
}