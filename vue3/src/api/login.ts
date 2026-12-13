import request from '@/utils/request'
import type { LoginResultVo } from '@/types/api'

/**
 * 登录入参
 *
 * email 与 mobile 任选其一（前端按输入内容判断填哪个），password 明文由后端校验，
 * code 是渠道编码（PC 站固定 0001，请求头也已带一份，这里保留请求体兼容旧网关）。
 */
export interface LoginPayload {
  email?: string
  mobile?: string
  password: string
  code: string
  /** 服务端下发的验证码凭据 id（登录接口必传，否则会被判成凭据不存在） */
  captchaId: string
  /** 滑块验证通过后的二次校验票据 */
  captchaVerification?: string
}

/** 登录接口 */
export function loginApi(params: LoginPayload) {
  return request<LoginResultVo>({
    url: '/ticketflow/user/user/login',
    method: 'post',
    // 直接透传整个 payload：登录入参每加一个字段（历史上是 captchaId/verification）
    // 都曾在解构时被漏掉，TypeScript 不会报错，只有联调时才会发现。
    data: params
  })
}

/** 退出登录 */
export function logoutApi(params: { code: string; token?: string }) {
  return request<null>({
    url: '/ticketflow/user/user/logout',
    method: 'post',
    data: params
  })
}

/** 是否需要验证码的判定结果（对照后端 CheckNeedCaptchaDataVo） */
interface CheckNeedCaptchaVo {
  verifyCaptcha?: boolean
  /** 唯一标识，注册接口需回传 */
  captchaId?: number | string
}

/** 检查当前是否需要验证码（登录/注册前调用） */
export function isCaptchaApi() {
  return request<CheckNeedCaptchaVo>({
    url: '/ticketflow/user/user/captcha/check/need',
    method: 'post'
  })
}

/**
 * 注册
 *
 * 字段对照后端 UserRegisterDto：password / confirmPassword / mobile / captchaId
 * 为 @NotBlank，其余为可选资料。不要多传 code 参数，后端不接收。
 */
export function registerApi(data: {
  mobile: string
  password: string
  confirmPassword: string
  captchaId: string
  captchaVerification?: string
  relName?: string
  name?: string
  gender?: number
}) {
  return request<boolean>({
    url: '/ticketflow/user/user/register',
    method: 'post',
    data: data
  })
}
