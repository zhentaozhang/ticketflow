/**
 * 功能开关
 *
 * 背景：环境变量读进来是字符串，用 `v-if="flag != 1"` 这类判断会踩隐式类型转换 ——
 * `'true' != 1` 恒为 true，导致「体验不支持」分支永远不会出现（开关形同虚设）。
 *
 * 这里统一把字符串配置解析成布尔值，避免依赖隐式类型转换。
 */

/** 布尔型环境变量的宽松解析：true/1/yes/on 视为真 */
function parseBooleanFlag(raw: unknown): boolean {
  if (typeof raw === 'boolean') return raw
  const v = String(raw ?? '').trim().toLowerCase()
  return v === 'true' || v === '1' || v === 'yes' || v === 'on'
}

/** 当前是否为体验账号：为真时账号设置等写操作被禁用 */
export const IS_EXPERIENCE_ACCOUNT = parseBooleanFlag(
  import.meta.env.VITE_EXPERIENCE_ACCOUNT_FLAG,
)

// 说明：前端不做请求签名。私钥随打包产物一起公开，等于任何拿到 JS 的人都能
// 伪造合法请求，签名不构成身份边界；身份校验由网关基于登录态完成。

/** 渠道编码，随请求头 code 下发给后端 */
export const CHANNEL_CODE = import.meta.env.VITE_CODE || '0001'
