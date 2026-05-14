import { createRouter, createWebHistory, type RouteRecordRaw } from "vue-router";
import { authRoutes } from "./routes/modules/auth";
import { commonRoutes } from "./routes/modules/common";
import { orderRoutes } from "./routes/modules/order";
import { accountRoutes } from "./routes/modules/account";

export const constantRoutes: RouteRecordRaw[] = [
    ...authRoutes,
    ...commonRoutes,
    ...orderRoutes,
    ...accountRoutes,
    {
        path: '/:pathMatch(.*)*',
        name: 'NotFound',
        component: () => import('@/views/404.vue'),
        // 404 是整屏页：不挂 Header / Footer，
        // 否则会凭空多出一条导航
        meta: { layout: 'blank', title: '页面不存在' }
    }
];

const router = createRouter({
    history: createWebHistory(),
    routes: constantRoutes,
    scrollBehavior(to, from, savedPosition) {
        if (savedPosition) {
            return savedPosition;
        } else {
            return { top: 0 };
        }
    },
});

export default router;
