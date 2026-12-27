/**
 * 虚拟排队室准入通行证本地存储。
 *
 * 放行后由排队室流程写入 sessionStorage，请求层统一读取并注入 X-Admission-Pass；
 * 通行证有短时有效期且由服务端下单时一次性消费。
 */
const PASS_STORAGE_KEY = 'ticketflow:admissionPass'

export function saveAdmissionPass(pass: string): void {
  sessionStorage.setItem(PASS_STORAGE_KEY, pass)
}

export function getAdmissionPass(): string | null {
  return sessionStorage.getItem(PASS_STORAGE_KEY)
}

export function clearAdmissionPass(): void {
  sessionStorage.removeItem(PASS_STORAGE_KEY)
}
