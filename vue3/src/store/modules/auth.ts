import { defineStore } from 'pinia'
import { loginApi, logoutApi, type LoginPayload } from '@/api/login'
import { CHANNEL_CODE } from '@/config/flags'
import { maskMobile } from '@/utils/mask'
import { isSuccessResponse } from '@/utils/response'

/**
 * 登录态 store —— 全站唯一的身份来源
 *
 * 只持久化 token / userId / name 三项：
 * - token 决定是否已登录；
 * - userId 供部分仍以后端 DTO 字段为准的接口使用（如订单列表、观演人列表）；
 * - name 用于顶部导航展示。
 * avatar / roles / permissions 没有任何写入点，不放进来（放进来只会是永远为空的死字段）。
 */
export const useAuthStore = defineStore('auth', {
  state: () => ({
    token: '',
    name: '',
    userId: '',
  }),
  // v4 用 pick（v3 的 paths 已废弃），写错会让 store 的 actions 全部失去类型
  persist: {
    pick: ['token', 'userId', 'name'],
  },
  actions: {
    async login(userInfo: LoginPayload) {
      const res = await loginApi(userInfo)
      if (isSuccessResponse(res) && res.data) {
        this.token = res.data.token
        this.userId = String(res.data.userId)
        // 登录接口只返回 userId 与 token，没有昵称字段。
        // 这里用脱敏后的手机号/邮箱作为展示名，避免把完整手机号暴露在导航栏上。
        const account = userInfo.mobile || userInfo.email || ''
        this.name = userInfo.mobile ? maskMobile(account) : account
        return res
      }
      return Promise.reject(res)
    },
    /** 仅清理本地会话状态，不调用后端登出接口（用于会话已失效或后端已主动注销会话的场景） */
    clearSession() {
      this.token = ''
      this.name = ''
      this.userId = ''
    },
    async logOut() {
      try {
        if (this.token) {
          await logoutApi({ code: CHANNEL_CODE, token: this.token })
        }
      } catch {
        // token 已过期/会话已被后端注销时，logout 接口会失败；
        // 本地状态仍然必须清掉，否则「退出登录」会把用户卡在登录态。
      } finally {
        // 无论登出接口成功与否都要清干净本地状态，
        // 否则接口失败会让用户卡在「点了退出但还是登录态」的状态里。
        this.clearSession()
      }
    },
  },
})
