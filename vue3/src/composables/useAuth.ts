import { computed } from 'vue'
import { useAuthStore } from '@/store/modules/auth'

/**
 * 身份访问 composable —— 全站唯一的身份入口
 *
 * 身份只能有一个来源：Pinia（persist 落 localStorage）。
 *
 * 不要引入 Cookie 或让 request 拦截器另读一份 token：多个来源生命周期不一致，
 * 会出现「Cookie 没了但 store 还在」的半登录状态 —— 守卫把用户踢去登录页，
 * 但请求拦截器还在带 token。也不要再包一层纯转发的 get/set 函数，
 * 那只会让「身份到底从哪来」看起来有多个答案。
 */
export function useAuth() {
  const store = useAuthStore()

  /** 是否已登录（token 非空即视为已登录，与路由守卫口径一致） */
  const isLoggedIn = computed(() => !!store.token)

  /** 用户 id（字符串形态，后端 DTO 里普遍按 String 传） */
  const userId = computed(() => (store.userId ? String(store.userId) : undefined))

  /** 展示名：登录时按「手机号打码 / 邮箱」写入 */
  const displayName = computed(() => store.name || '')

  /** 头像：后端 UserLoginVo 不下发头像，统一用本地占位 */
  async function login(payload: {
    email: string
    mobile: string
    password: string
    code: string
  }) {
    return store.login(payload)
  }

  async function logout(): Promise<void> {
    await store.logOut()
  }

  return { isLoggedIn, userId, displayName, login, logout }
}
