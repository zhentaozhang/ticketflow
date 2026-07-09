/// <reference types="vite/client" />

interface ImportMetaEnv {
  /** 接口前缀，开发环境由 vite proxy 转发 */
  readonly VITE_APP_BASE_API: string
  /** 站点对外地址 */
  readonly VITE_APP_URL: string
  /** 渠道编码，随请求头 code 下发 */
  readonly VITE_CODE: string
  /** 建单链路版本：v1 | v2 */
  readonly VITE_CREATE_ORDER_VERSION: string
  /** 是否体验账号：'true' | '1' 表示是 */
  readonly VITE_EXPERIENCE_ACCOUNT_FLAG: string
  /** ICP 备案号，未配置时页脚不展示该项 */
  readonly VITE_SITE_ICP?: string
  /** 项目仓库地址，未配置时帮助中心不展示相关入口 */
  readonly VITE_REPOSITORY_URL?: string
}

interface ImportMeta {
  readonly env: ImportMetaEnv
}

/**
 * nprogress 自身不带类型声明（@types/nprogress 未安装），
 * 这里只声明本项目和 permission.ts 实际用到的三个成员，避免整包 any。
 */
declare module 'nprogress' {
  interface NProgressOptions {
    minimum?: number
    template?: string
    easing?: string
    speed?: number
    trickle?: boolean
    trickleSpeed?: number
    showSpinner?: boolean
    parent?: string
  }
  interface NProgress {
    configure(options: NProgressOptions): NProgress
    start(): NProgress
    done(force?: boolean): NProgress
    inc(amount?: number): NProgress
    set(amount: number): NProgress
    status: number | null
  }
  const nprogress: NProgress
  export default nprogress
}

declare module '*.vue' {
  import type { DefineComponent } from 'vue'
  const component: DefineComponent<Record<string, unknown>, Record<string, unknown>, unknown>
  export default component
}

/** 目录形式的组件导入（@/components/Pagination）显式声明，否则 node 解析不到 .vue 扩展名 */
declare module '@/components/Pagination' {
  const component: import('vue').DefineComponent
  export default component
}
