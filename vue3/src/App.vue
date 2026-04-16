<template>
  <!-- 全量引入时 locale 通过 app.use(ElementPlus, { locale }) 下发；
       改为按需后没有插件实例，需要用 ElConfigProvider 提供中文语言包，
       否则日期选择器、分页等内置文案会退回英文。 -->
  <el-config-provider :locale="zhCn">
    <!--
      布局由路由 meta.layout 决定，URL 一个字节都没变：
      - 'blank'   → 登录 / 注册 / 404（无 Header、无 Footer）
      - 'account' → 账户中心（Header + 左侧导航 + Footer）
      - 默认      → Header + 内容 + Footer
      布局不能在视图里各写一份：页面漏写就少一块，写错条件
      （如 header 内部的 isShowHeader）就漏隐藏。

      router-view 的 key 用路由名而不是 fullPath：
      fullPath 含 query，任何筛选参数变化都会把整个页面销毁重建，
      Header、列表数据、滚动位置全部从头来过。
    -->
    <component :is="layout">
      <router-view v-slot="{ Component, route: r }">
        <keep-alive :include="KEEP_ALIVE_ROUTES">
          <component :is="Component" :key="r.name ?? r.path" />
        </keep-alive>
      </router-view>
    </component>
  </el-config-provider>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import DefaultLayout from '@/layouts/DefaultLayout.vue'
import BlankLayout from '@/layouts/BlankLayout.vue'
import AccountLayout from '@/layouts/AccountLayout.vue'
import { useTheme } from '@/composables/useTheme'

/**
 * 需要缓存的页面
 *
 * 只放「列表/内容型、重新进入时重建成本明显高于缓存成本」的页面。
 * 刻意不包含以下页面：
 * - order/index（下单确认）：带轮询定时器与一次性下单上下文，缓存会导致
 *   onBeforeUnmount 不触发、定时器残留、用户回到页面看到过期票档
 * - login / register：缓存后表单与已填手机号会残留，且登录态变化后不应复用
 * - 支付相关页面：每次都必须拿到最新订单状态
 *
 * 注意：keep-alive 的 include 匹配的是组件 name（编译产物里的 __name 或
 * defineOptions 的 name），SFC 不显式声明时取文件名。
 * 这三个视图都在自己的 <script setup> 里写了 defineOptions({ name }), 不要删。
 */
const KEEP_ALIVE_ROUTES = ['AllType', 'Help', 'OrderManagement']

const LAYOUTS = {
  blank: BlankLayout,
  account: AccountLayout,
  default: DefaultLayout,
} as const

const route = useRoute()

const layout = computed(() => {
  const name = route.meta.layout
  return (name && LAYOUTS[name]) || LAYOUTS.default
})

// 主题初始化放在应用根：BlankLayout（登录/注册/404）不渲染 Header，
// 若挂在 Header 的 onMounted 里，这些入口永远不会应用已保存的暗色偏好。
// 在 setup 期同步调用，避免首帧闪一次亮色。
useTheme().initTheme()
</script>
