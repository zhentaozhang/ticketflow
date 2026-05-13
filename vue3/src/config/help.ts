/**
 * 帮助中心的分区定义
 *
 * 「哪个条目对应哪个页面」这个事实只在这里声明一次。
 * 不要再分散到侧栏菜单数组、模板里平铺的 `v-if="activeTab === 'xxx'"`、
 * 页脚手拼的 `/help/xxx` 链接、或者校验 query 的白名单里 ——
 * 改一个 key 就要同步四处，漏一处就是死链或空白页。
 *
 * 路由、菜单、页脚都从 HELP_TABS 派生。
 *
 * `key` 保留旧语义（`/help?tab=faq`），因为外部可能已经收藏或分享过这类链接；
 * 路由层会把这种旧链接重定向到新的子路由，URL 变成 `/help/faq`。
 */
interface HelpTab {
  /** 兼容用的 query 值，仅供 `/help?tab=key` 这类已分享链接重定向 */
  key: string
  label: string
  /** 子路由 name，菜单与页脚都用 name 跳转，避免手拼路径出错 */
  routeName: string
  /** 子路由 path（相对父级 /help） */
  path: string
}

export const HELP_TABS: readonly HelpTab[] = [
  { key: 'faq', label: '常见问题', routeName: 'HelpFaq', path: 'faq' },
  { key: 'buy-guide', label: '如何购票', routeName: 'HelpBuyGuide', path: 'buy-guide' },
  { key: 'refund-policy', label: '退换说明', routeName: 'HelpRefundPolicy', path: 'refund-policy' },
  { key: 'about', label: '公司介绍', routeName: 'HelpAbout', path: 'about' },
  { key: 'contact', label: '联系我们', routeName: 'HelpContact', path: 'contact' },
  { key: 'join', label: '加入我们', routeName: 'HelpJoin', path: 'join' },
  { key: 'user-agreement', label: '用户协议', routeName: 'HelpUserAgreement', path: 'user-agreement' },
  { key: 'privacy-policy', label: '隐私政策', routeName: 'HelpPrivacyPolicy', path: 'privacy-policy' },
] as const

/** `/help` 直接访问时落到哪一页 */
const DEFAULT_HELP_TAB_KEY = 'faq'

/** 侧栏分组：只存 key，label 与路由从 HELP_TABS 查 */
export const HELP_MENU_GROUPS: ReadonlyArray<{ title: string; keys: readonly string[] }> = [
  { title: '帮助中心', keys: ['faq', 'buy-guide', 'refund-policy'] },
  { title: '关于我们', keys: ['about', 'contact', 'join'] },
  { title: '服务条款', keys: ['user-agreement', 'privacy-policy'] },
] as const

/** 侧栏/页脚共用的「分组 + 已解析分区」结构 */
export interface HelpMenuGroup {
  title: string
  items: HelpTab[]
}

/** 把 HELP_MENU_GROUPS 里的 key 解析成完整分区，页脚与帮助中心共用 */
export function getHelpMenuGroups(): HelpMenuGroup[] {
  return HELP_MENU_GROUPS.map((group) => ({
    title: group.title,
    items: group.keys.flatMap((key) => {
      const tab = HELP_TABS.find((item) => item.key === key)
      return tab ? [tab] : []
    }),
  }))
}

/** 按旧 query 值找分区；找不到返回 undefined（调用方决定是否回退默认页） */
function findHelpTabByKey(key: unknown): HelpTab | undefined {
  if (typeof key !== 'string') return undefined
  return HELP_TABS.find((tab) => tab.key === key)
}

/**
 * 旧链接 `/help?tab=xxx` → 新子路由 name
 *
 * 非法或缺失的 tab 一律回退到默认页，不要渲染「没有这个帮助条目」的空态：
 * 那样地址栏还留着错误参数，用户会以为页面坏了。
 */
export function resolveHelpRouteName(key: unknown): string {
  const tab = findHelpTabByKey(key)
  if (tab) return tab.routeName
  return HELP_TABS.find((item) => item.key === DEFAULT_HELP_TAB_KEY)!.routeName
}
