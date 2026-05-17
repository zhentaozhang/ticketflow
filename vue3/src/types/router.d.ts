/**
 * 路由元信息类型
 *
 * meta 的形状在这里显式声明，写错键名 vue-tsc 直接报错。
 * 不要靠断言绕过（`route.meta?.layout as keyof typeof LAYOUTS`、
 * `record.meta?.requiresAuth` 当 any 用）：那样路由模块里写错一个键名
 * （`requireAuth`、`layouts`）既不会报错也不会生效 —— 页面既不拦截也不套布局，
 * 只能靠肉眼发现。
 */
import 'vue-router'

declare module 'vue-router' {
  interface RouteMeta {
    /** 需要登录才能访问；唯一的鉴权表达方式，见 src/permission.ts */
    requiresAuth?: boolean
    /** 页面套哪套外壳，缺省为 default。见 src/App.vue 的 LAYOUTS */
    layout?: 'blank' | 'account' | 'default'
    /** 浏览器标签页标题，缺省回退到站点标题 */
    title?: string
  }
}
