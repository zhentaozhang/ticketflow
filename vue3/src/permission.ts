import router from './router'
import NProgress from 'nprogress'
import 'nprogress/nprogress.css'
import { toast } from '@/utils/toast'
import { useAuthStore } from '@/store/modules/auth'
import { SITE } from '@/config/site'
import type { RouteLocationNormalized, NavigationGuardNext } from 'vue-router'

NProgress.configure({ showSpinner: false })

/** 仅未登录可访问的页面：已登录用户访问时直接回首页 */
const GUEST_ONLY_PATHS: string[] = ['/login', '/register']

/**
 * 全局前置守卫 —— 全项目唯一的鉴权入口
 *
 * 鉴权规则唯一的表达方式是路由 meta.requiresAuth；不要新增第二套 beforeEach，
 * 两处规则会互相矛盾（如 /register 放行与拦截相反），一次导航串联两条守卫
 * 既重复判断也给出矛盾的跳转结果。
 */
router.beforeEach((to: RouteLocationNormalized, _from: RouteLocationNormalized, next: NavigationGuardNext) => {
  NProgress.start()

  // 鉴权只读 store，不读 Cookie：Cookie 是会话级的，关掉浏览器就失效，
  // 而 store 持久化在 localStorage 里，两者生命周期不一致会出现「半登录」。
  const authStore = useAuthStore()
  const hasToken = !!authStore.token

  if (hasToken) {
    if (GUEST_ONLY_PATHS.includes(to.path)) {
      next({ path: '/' })
    } else {
      next()
    }
    return
  }

  // 未登录：受保护路由跳登录，并带上原始目标供登录后回跳
  if (to.matched.some((record) => record.meta?.requiresAuth)) {
    toast.warning('请先登录后再进行操作')
    next({ path: '/login', query: { redirect: to.fullPath } })
    return
  }

  next()
})

router.afterEach((to: RouteLocationNormalized) => {
  NProgress.done()
  // 每个页面一个标签页标题：全站恒定一个标题时，
  // 同时开几个标签页（列表 / 详情 / 订单）完全分不清哪个是哪个。
  // 标题走路由 meta.title，没声明的页面回退到站点标题。
  document.title = to.meta.title ? `${to.meta.title} - ${SITE.name}` : SITE.name
})

export default router
