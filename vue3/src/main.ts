import { createApp } from 'vue'
import App from './App.vue'
import router from './router'
import '@/assets/styles/index.scss' // 全局样式与设计令牌

import { createPinia } from 'pinia'
import piniaPluginPersistedstate from 'pinia-plugin-persistedstate'
import './permission'

// Element Plus 按需引入
//
// 不要全量注册：`app.use(ElementPlus)` + 全量 CSS + 遍历 ElementPlusIconsVue
// 三者叠加会让 element-plus 单独占 951 KB JS 与 360 KB CSS，而
// unplugin-vue-components 已经在按需解析模板里的 el-* 组件，全量注册反而把
// 按需结果完全覆盖掉。
//
// 现在：
// - 模板中的组件由 Components({resolvers:[ElementPlusResolver()]}) 按需解析
// - 编程式 API（ElMessage/ElMessageBox）用的是显式 import，不走 AutoImport，
//   所以它们的样式需要在这里显式引入
// - 图标改为各文件显式 import（已逐个核对），不再全局注册
import 'element-plus/es/components/message/style/css'
import 'element-plus/es/components/message-box/style/css'

// 分页组件
import Pagination from '@/components/Pagination'

const app = createApp(App)

app.component('Pagination', Pagination)

// Pinia 必须先于 router 安装：permission.ts 的全局守卫里会 useAuthStore()，
// 守卫在首次导航时就会执行，彼时若 Pinia 尚未安装会直接抛错。
const pinia = createPinia()
pinia.use(piniaPluginPersistedstate)
app.use(pinia)
app.use(router)
app.mount('#app')
