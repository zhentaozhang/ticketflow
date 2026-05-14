import type { RouteRecordRaw } from 'vue-router'

export const accountRoutes: RouteRecordRaw[] = [
    {
        path: '/personInfo/index',
        name: 'PersonInfo',
        component: () => import('@/views/personInfo/index.vue'),
        meta: { requiresAuth: true, layout: 'account', title: '个人信息' }
    },
    {
        path: '/personInfo/ticketUser',
        name: 'TicketUser',
        component: () => import('@/views/personInfo/ticketUser.vue'),
        meta: { requiresAuth: true, layout: 'account', title: '常用购票人' }
    }, 
    {
        path: '/accountSettings/index',
        name: 'AccountSettings',
        component: () => import('@/views/accountSettings/index.vue'),
        meta: { requiresAuth: true, layout: 'account', title: '账号设置' }
    }, 
    {
        path: '/orderManagement/index',
        name: 'OrderManagement',
        component: () => import('@/views/orderManagement/index.vue'),
        meta: { requiresAuth: true, layout: 'account', title: '订单管理' }
    }, 
    {
        path: '/orderManagement/orderDetail/:orderNumber',
        name: 'orderDetail',
        component: () => import('@/views/orderManagement/orderDetail.vue'),
        // 详情页只有 Header + Footer、没有左侧导航，
        // 放进 account 布局会改变外观，这里维持默认布局
        meta: { requiresAuth: true, title: '订单详情' }
    }, 
    {
        path: '/accountSettings/editPassword',
        name: 'EditPassword',
        component: () => import('@/views/accountSettings/components/editPassword.vue'),
        meta: { requiresAuth: true, layout: 'account', title: '修改密码' }
    },
    {
        path: '/accountSettings/email',
        name: 'EditEmail',
        component: () => import('@/views/accountSettings/components/email.vue'),
        meta: { requiresAuth: true, layout: 'account', title: '绑定邮箱' }
    },
    {
        path: '/accountSettings/mobile',
        name: 'EditMobile',
        component: () => import('@/views/accountSettings/components/mobile.vue'),
        meta: { requiresAuth: true, layout: 'account', title: '绑定手机' }
    },
    {
        path: '/accountSettings/authentication',
        name: 'Authentication',
        component: () => import('@/views/accountSettings/components/authentication.vue'),
        meta: { requiresAuth: true, layout: 'account', title: '实名认证' }
    }
];
