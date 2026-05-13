/**
 * 站点级常量
 *
 * 站点级写死值（备案号、仓库链接、版权年份）统一收到这里，改一次就全站生效。
 * 备案号走环境变量：未配置时不渲染那一行，避免上线后展示假备案号。
 */
export const SITE = {
  name: 'TicketFlow',
  slogan: '为您提供极致的购票体验',
  // 从构建环境注入，默认指向当前仓库；换仓库时不用改代码
  repositoryUrl: (import.meta.env.VITE_REPOSITORY_URL ?? '').trim(),
  icp: (import.meta.env.VITE_SITE_ICP ?? '').trim(),
  copyrightYear: new Date().getFullYear(),
} as const
