import type { RouteRecordRaw } from 'vue-router'
import { resolveHelpRouteName } from '@/config/help'

export const commonRoutes: RouteRecordRaw[] = [
    {
        path: "/",
        redirect: '/index',
    },
    {
        path: '/index',
        name: 'Home',
        component: () => import('@/views/home/index.vue'),
        meta: { title: '首页' },
    },
    {
        path: '/allType/index',
        name: 'AllType',
        component: () => import('@/views/allType/index.vue'),
        meta: { title: '全部分类' },
    },
    {
        path: '/contentDetail/index/:id',
        name: 'detail',
        component: () => import('@/views/contentDetail/index.vue'),
        meta: { title: '演出详情' },
    },
    /**
     * 帮助中心
     *
     * 每个分区是一条子路由，父级只渲染侧栏与页头（router-view 换内容）。
     * 不要退回成单个页面靠 query 决定渲染哪个面板：那样无法懒加载、
     * 无法在新标签页单独打开一条、分享出去的链接里还带着 `?tab=` 这种实现细节。
     *
     * - 地址是真实路径 `/help/faq`，可收藏、可分享；
     * - 各分区独立 chunk，首屏只加载当前那一个；
     * - `/help` 本身重定向到默认分区，不留一个「什么都没有」的空壳页面。
     *
     * 旧链接 `/help?tab=xxx` 由下面的兼容路由接住并重定向，
     * 因为外部可能已经收藏或分享过这类地址。
     */
    {
        path: '/help',
        component: () => import('@/views/help/index.vue'),
        meta: { title: '帮助中心' },
        children: [
            {
                path: '',
                /**
                 * 访问 /help 或旧链接 /help?tab=xxx 都从这里进来。
                 *
                 * 用 redirect 函数而不是让 index.vue 自己判断：
                 * 地址栏会被替换成真实子路径（/help/faq），
                 * 用户刷新或复制链接都落在同一个分区上。
                 * resolveHelpRouteName 对缺失/非法的 tab 回退到默认分区。
                 *
                 * 这里显式给 `query: {}`：vue-router 在 redirect 到具名路由时
                 * 会默认继承原 query，结果是 /help/refund-policy?tab=refund-policy
                 * —— 已经用路径表达了分区，query 就是残留的实现细节。
                 */
                redirect: (to) => ({ name: resolveHelpRouteName(to.query.tab), query: {} }),
            },
            {
                path: 'faq',
                name: 'HelpFaq',
                component: () => import('@/views/help/components/HelpFaqPanel.vue'),
                meta: { title: '常见问题' },
            },
            {
                path: 'buy-guide',
                name: 'HelpBuyGuide',
                component: () => import('@/views/help/components/HelpGuidePanel.vue'),
                meta: { title: '如何购票' },
            },
            {
                path: 'refund-policy',
                name: 'HelpRefundPolicy',
                component: () => import('@/views/help/components/HelpRefundPanel.vue'),
                meta: { title: '退换说明' },
            },
            {
                path: 'about',
                name: 'HelpAbout',
                component: () => import('@/views/help/components/HelpAboutPanel.vue'),
                meta: { title: '公司介绍' },
            },
            {
                path: 'contact',
                name: 'HelpContact',
                component: () => import('@/views/help/components/HelpContactPanel.vue'),
                meta: { title: '联系我们' },
            },
            {
                path: 'join',
                name: 'HelpJoin',
                component: () => import('@/views/help/components/HelpJoinPanel.vue'),
                meta: { title: '加入我们' },
            },
            {
                path: 'user-agreement',
                name: 'HelpUserAgreement',
                // 用户协议与隐私政策共用一套排版，靠 doc-key 区分内容
                component: () => import('@/views/help/components/HelpLegalPanel.vue'),
                props: { docKey: 'user-agreement' },
                meta: { title: '用户协议' },
            },
            {
                path: 'privacy-policy',
                name: 'HelpPrivacyPolicy',
                component: () => import('@/views/help/components/HelpLegalPanel.vue'),
                props: { docKey: 'privacy-policy' },
                meta: { title: '隐私政策' },
            },
        ],
    }
];
