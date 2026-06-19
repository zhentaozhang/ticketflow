<template>
  <AuthLayout
    form-title="欢迎登录"
    showcase-title="为热爱 · 赴现场"
    showcase-subtitle="海量热门演唱会、话剧、体育赛事极速在线选座购票"
    :features="SHOWCASE_FEATURES"
  >
    <el-form ref="loginRef" :model="loginForm" label-position="top">
            <div class="error-tips" v-if="isTips">
              <el-icon color="#F56C6C"><WarningFilled /></el-icon>
              <span>{{ tipsContent }}</span>
            </div>

            <el-form-item label="账号" prop="userName">
              <el-input v-model="userName" placeholder="手机号 / 邮箱地址" size="large" :prefix-icon="User" />
            </el-form-item>

            <el-form-item label="密码" prop="password">
              <el-input
                type="password"
                show-password
                v-model="loginForm.password"
                placeholder="请输入登录密码"
                size="large"
                :prefix-icon="Lock"
                @keyup.enter="handleLogin"
              />
            </el-form-item>

            <el-button
              :loading="loading"
              size="large"
              type="primary"
              class="submit-btn"
              @click.prevent="handleLogin"
            >
              <span v-if="!loading">登 录</span>
              <span v-else>登 录 中...</span>
            </el-button>

            <div class="form-footer">
              <span>还没有账号？</span>
              <router-link to="/register" class="register-link">免费注册 →</router-link>
            </div>
    </el-form>
  </AuthLayout>
</template>

<script setup lang="ts">
import { getErrorMessage } from '@/utils/error'
import { isPhoneNumber, isEmailAddress } from '@/utils/validators'
import { ref } from 'vue'
import type { FormInstance } from 'element-plus/es/components/form/index'
import { useAuthStore } from '@/store/modules/auth'
import { useRouter, useRoute } from 'vue-router'
import { CHANNEL_CODE } from '@/config/flags'
import { User, Lock, WarningFilled } from '@element-plus/icons-vue'
import AuthLayout from '@/components/auth-layout/index.vue'
import type { ShowcaseFeature } from '@/components/auth-showcase/index.vue'

interface LoginForm {
  email: string
  mobile: string
  password: string
  code: string
}

const userStore = useAuthStore()
const router = useRouter()
const route = useRoute()
const loading = ref<boolean>(false)
/** 左侧品牌面板的卖点：icon 用枚举名，由 AuthShowcase 映射成 Element Plus 图标 */
const SHOWCASE_FEATURES: ShowcaseFeature[] = [
  { icon: 'bolt', title: '毫秒级抢票引擎', desc: '高并发秒级配票体系' },
  { icon: 'ticket', title: '智能电子票包', desc: '无需取票 扫码快速入场' },
  { icon: 'lock', title: '100% 实名保真', desc: '一票一证 购票保障' },
]
const isTips = ref<boolean>(false)
const tipsContent = ref<string>('')
/**
 * 表单实例
 *
 * 不要用 getCurrentInstance().proxy.$refs 取表单实例：proxy.$refs 的元素类型
 * 是 unknown，validate() 上没有任何类型信息，且 getCurrentInstance 在 setup
 * 之外（或被抽成 composable 后）会拿到 null。直接声明 ref 既能拿到 ElForm
 * 的完整类型，也不依赖实例上下文。
 */
const loginRef = ref<FormInstance>()

const userName = ref<string>('')
const loginForm = ref<LoginForm>({
  email: '',
  mobile: '',
  password: '',
  code: CHANNEL_CODE,
})


function handleLogin(): void {
  loginForm.value.email = ''
  loginForm.value.mobile = ''
  if (isEmailAddress(userName.value)) {
    loginForm.value.email = userName.value
  } else if (isPhoneNumber(userName.value)) {
    loginForm.value.mobile = userName.value
  } else {
    isTips.value = true
    tipsContent.value = '请输入正确的手机号或邮箱'
    return
  }

  loginRef.value?.validate((valid: boolean) => {
    if (valid) {
      loading.value = true
      userStore.login(loginForm.value).then(() => {
        loading.value = false
        /**
         * 登录后回跳
         *
         * redirect 来自 URL query，任何人都能构造
         * `/login?redirect=https://evil.example`，直接 router.push 会把人带到站外。
         * 只接受以单个 / 开头的站内路径（`//host` 是协议相对 URL，也要排除）。
         */
        const raw = route.query.redirect
        const target = typeof raw === 'string' && /^\/(?!\/)/.test(raw) ? raw : '/'
        router.replace(target)
      }).catch((response: unknown) => {
        // 登录失败时 store 会把整个响应对象 reject 出来（带 message），
        // 也兼容后端直接 reject 字符串的情况，交给 getErrorMessage 统一取文案
        loading.value = false
        isTips.value = true
        tipsContent.value = getErrorMessage(response, '登录失败，请检查账号密码')
      })
    }
  })
}
</script>

