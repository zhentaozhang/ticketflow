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

    <!-- 登录验证码：与注册共用 Verify 组件与 /user/captcha/check/need 判定 -->
    <template #after>
      <Verify
        mode="pop"
        :captchaType="captchaType"
        :imgSize="{ width: '400px', height: '200px' }"
        ref="verify"
        @success="handleCaptchaSuccess"
      />
    </template>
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
import Verify from '@/components/verifition/Verify.vue'
import { isCaptchaApi } from '@/api/login'
import { isSuccessResponse } from '@/utils/response'
import { ElMessage } from 'element-plus/es/components/message/index'
import type { ShowcaseFeature } from '@/components/auth-showcase/index.vue'

interface LoginForm {
  email: string
  mobile: string
  password: string
  code: string
  /** 验证码凭据 id，由 /user/captcha/check/need 下发 */
  captchaId: string
  /** 滑块二次校验票据 */
  captchaVerification: string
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
  captchaId: '',
  captchaVerification: '',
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

  loginRef.value?.validate(async (valid: boolean) => {
    if (!valid) return
    loading.value = true
    try {
      // 验证码校验放在提交之前：登录强制验证（后端 always-verify 默认 1），
      // 不先过这一关，请求会被服务端直接拒成「验证码凭据不存在」。
      const needCaptcha = await prepareCaptcha()
      if (needCaptcha === null) {
        loading.value = false
        return
      }
      if (needCaptcha) {
        // 需要验证：弹滑块，验证通过后由 handleCaptchaSuccess 继续登录
        onShow('blockPuzzle')
        loading.value = false
        return
      }
      await submitLogin()
    } catch (err) {
      loading.value = false
      isTips.value = true
      tipsContent.value = getErrorMessage(err, '登录失败，请稍后重试')
    }
  })
}

/**
 * 提交登录。
 *
 * 与「滑块验证通过」是两个入口共用这一处，避免两遍写同样的成功/失败处理。
 */
async function submitLogin(): Promise<void> {
  loading.value = true
  try {
    await userStore.login(loginForm.value)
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
  } catch (response: unknown) {
    // 登录失败时 store 会把整个响应对象 reject 出来（带 message），
    // 也兼容后端直接 reject 字符串的情况，交给 getErrorMessage 统一取文案
    loading.value = false
    isTips.value = true
    tipsContent.value = getErrorMessage(response, '登录失败，请检查账号密码')
  }
}

// ==================== 验证码 ====================

const verify = ref<{ show: () => void } | null>(null)
const captchaType = ref<string>('')

function onShow(type: string): void {
  captchaType.value = type
  verify.value?.show()
}

/**
 * 向服务端取一枚验证码凭据，并返回「本次是否需要人工验证」。
 *
 * 判定完全由服务端做（ticketflow.captcha.always-verify 默认 1 = 强制），
 * 前端只是照着执行——不能靠前端参数跳过它。
 *
 * @returns true=需要弹验证，false=可直接提交，null=取凭据失败（已提示，调用方应中止）
 */
async function prepareCaptcha(): Promise<boolean | null> {
  const response = await isCaptchaApi()
  if (!isSuccessResponse(response) || !response.data) {
    ElMessage.error(response?.message || '验证码服务异常，请稍后重试')
    return null
  }
  const { verifyCaptcha, captchaId } = response.data
  loginForm.value.captchaId = String(captchaId ?? '')
  return !!verifyCaptcha
}

/**
 * 滑块验证通过：拿到票据后重新取一枚凭据再登录。
 *
 * 上一枚 captchaId 已被验证流程消费（与注册同一条约束），直接复用会让服务端判成
 * 「凭据不存在」。
 */
async function handleCaptchaSuccess(verification: string): Promise<void> {
  if (!verification) return
  loginForm.value.captchaVerification = verification
  loading.value = true
  try {
    const needCaptcha = await prepareCaptcha()
    if (needCaptcha === null) return
    await submitLogin()
  } catch (err) {
    isTips.value = true
    tipsContent.value = getErrorMessage(err, '登录失败，请稍后重试')
  } finally {
    loading.value = false
  }
}
</script>

