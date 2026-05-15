import type { RouteRecordRaw } from 'vue-router'

export const authRoutes: RouteRecordRaw[] = [
    {
        path: '/login',
        name: 'Login',
        component: () => import('@/views/login.vue'),
        // 整屏页：不挂 Header / Footer（Header 内的 isShowHeader 判断覆盖不到 /register）
        meta: { layout: 'blank', title: '登录' }
    },
    {
        path: '/register',
        name: 'Register',
        component: () => import('@/views/register.vue'),
        meta: { layout: 'blank', title: '注册' }
    }
];
