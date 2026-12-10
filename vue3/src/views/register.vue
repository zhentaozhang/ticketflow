<template>
  <AuthLayout
    form-title="会员注册"
    showcase-title="注册新账号"
    showcase-subtitle="即刻加入 TicketFlow，开启无忧购票体验"
    :features="SHOWCASE_FEATURES"
  >
    <el-form ref="registerRef" :model="registerForm" :rules="registerRules" label-position="top">
            <el-form-item label="手机号码" prop="mobile">
              <el-input v-model="registerForm.mobile" placeholder="请输入11位手机号码" size="large" maxlength="11">
                <template #prepend>
                  <span class="region-code">中国 +86</span>
                </template>
              </el-input>
            </el-form-item>

            <el-form-item label="设置密码" prop="password">
              <el-input
                v-model="registerForm.password"
                type="password"
                show-password
                placeholder="6-20位字母、数字或符号组合"
                size="large"
              />
            </el-form-item>

            <el-form-item label="确认密码" prop="confirmPassword">
              <el-input
                v-model="registerForm.confirmPassword"
                type="password"
                show-password
                placeholder="请再次输入密码"
                size="large"
              />
            </el-form-item>

            <div class="terms-checkbox">
              <el-checkbox v-model="checkBox" @change="boxChange" />
              <span class="terms-text" :style="chkStyle">
                我已阅读并同意
                <router-link class="link" :to="{ name: 'HelpUserAgreement' }" target="_blank">《TicketFlow服务协议》</router-link>
                与
                <router-link class="link" :to="{ name: 'HelpPrivacyPolicy' }" target="_blank">《隐私政策》</router-link>
              </span>
            </div>

            <el-button
              size="large"
              type="primary"
              class="submit-btn"
              :loading="loading"
              @click.prevent="handleAgreeLogin"
            >
              <span v-if="!loading">同意并注册</span>
              <span v-else>正在处理...</span>
            </el-button>

            <div class="form-footer">
              <span>已有账号？</span>
              <router-link to="/login" class="login-link">立即登录 →</router-link>
            </div>
    </el-form>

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
import Verify from '@/components/verifition/Verify.vue'
import { ref } from 'vue'
import type { FormInstance } from 'element-plus/es/components/form/index'
import { isCaptchaApi, registerApi } from '@/api/login'
import { ElMessage } from 'element-plus/es/components/message/index'
import { useRouter } from 'vue-router'
import AuthLayout from '@/components/auth-layout/index.vue'
import type { ShowcaseFeature } from '@/components/auth-showcase/index.vue'
import { getErrorMessage } from '@/utils/error'
import { isSuccessResponse } from '@/utils/response'
import {
  PHONE_PATTERN,
  PASSWORD_RULE_MESSAGE,
  isStrongPassword,
} from '@/utils/validators'

/** 表单实例：直接用 ref 拿到 ElForm 类型，见 login.vue 中同一处说明 */
const registerRef = ref<FormInstance>()
const router = useRouter()
const loading = ref<boolean>(false)
/** 左侧品牌面板的卖点：icon 用枚举名，由 AuthShowcase 映射成 Element Plus 图标 */
const SHOWCASE_FEATURES: ShowcaseFeature[] = [
  { icon: 'ticket', title: '海量热演票源', desc: '覆盖全国数百城市展演' },
  { icon: 'bolt', title: '极速出票服务', desc: '下单即刻锁定理想席位' },
  { icon: 'gift', title: '新人专属礼包', desc: '注册即享首单优惠提醒' },
]
const checkBox = ref<boolean>(false)
const chkStyle = ref<Record<string, string>>({})

interface RegisterForm {
  password: string
  confirmPassword: string
  captchaId: string
  mobile: string
  captchaVerification?: string
}

const registerForm = ref<RegisterForm>({
  password: '',
  confirmPassword: '',
  captchaId: '',
  mobile: ''
})

const validatePhone = (_rule: unknown, value: string, callback: (err?: Error) => void): void => {
  if (!value) {
    callback(new Error('手机号码不能为空'))
  } else if (!PHONE_PATTERN.test(value)) {
    callback(new Error('请输入正确的手机号码'))
  } else {
    callback()
  }
}

const validatePassword = (_rule: unknown, value: string, callback: (err?: Error) => void): void => {
  if (!value) {
    callback(new Error('请输入密码'))
  } else if (!isStrongPassword(value)) {
    callback(new Error(PASSWORD_RULE_MESSAGE))
  } else {
    callback()
  }
}

const equalToPassword = (_rule: unknown, value: string, callback: (err?: Error) => void): void => {
  if (registerForm.value.password !== value) {
    callback(new Error('两次输入的密码不一致'))
  } else {
    callback()
  }
}

const registerRules = ref({
  mobile: [{ required: true, trigger: 'blur', validator: validatePhone }],
  password: [
    { required: true, validator: validatePassword, trigger: ['blur', 'change'] },
  ],
  confirmPassword: [
    { required: true, trigger: 'blur', message: '请再次输入您的密码' },
    { required: true, validator: equalToPassword, trigger: 'blur' }
  ],
})

/**
 * 注册提交 —— 唯一下单口
 *
 * 注册只能有一个入口：不需要验证码时直接调，验证码通过后再取一次 captchaId 调，
 * 都走这里。不要拆成两份几乎逐字相同的逻辑各自维护 loading、成功提示、
 * 跳转、错误文案 —— 改一处必忘一处。
 */
async function submitRegister(): Promise<void> {
  loading.value = true
  try {
    const response = await registerApi(registerForm.value)
    if (!isSuccessResponse(response)) {
      ElMessage.error(response?.message || '注册失败，请稍后重试')
      return
    }
    ElMessage.success('注册成功，正在跳转登录页...')
    setTimeout(() => {
      router.push({ name: 'Login' })
      reset()
    }, 600)
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '网络异常，注册请求失败'))
  } finally {
    loading.value = false
  }
}

/**
 * 取一个可用的 captchaId 并写入表单
 *
 * 后端注册时会按 captchaId 从 Redis 读「这条凭据是否需要验证码」，
 * 所以无论走不走验证码，注册前都必须先拿到 captchaId。
 */
async function prepareCaptcha(): Promise<{ verifyCaptcha: boolean } | null> {
  const response = await isCaptchaApi()
  if (!isSuccessResponse(response) || !response.data) {
    ElMessage.error(response?.message || '获取验证码服务异常，请稍后重试')
    return null
  }
  const { verifyCaptcha, captchaId } = response.data
  registerForm.value.captchaId = String(captchaId ?? '')
  return { verifyCaptcha: !!verifyCaptcha }
}

function handleAgreeLogin(): void {
  if (!checkBox.value) {
    chkStyle.value = { color: '#EF4444' }
    ElMessage.warning('请勾选同意《TicketFlow服务协议》与《隐私政策》')
    return
  }
  chkStyle.value = { color: 'var(--tf-text-secondary)' }

  registerRef.value?.validate(async (valid: boolean) => {
    if (!valid) return

    loading.value = true
    try {
      const result = await prepareCaptcha()
      if (!result) return
      // 需要验证码时先弹验证，验证通过由 handleValueFromChild 继续提交
      if (result.verifyCaptcha) {
        onShow('blockPuzzle')
        return
      }
      await submitRegister()
    } catch (err) {
      ElMessage.error(getErrorMessage(err, '网络连接超时，请确认网关与后端微服务正常运行'))
    } finally {
      loading.value = false
    }
  })
}

function boxChange(val: boolean): void {
  if (val) {
    chkStyle.value = { color: 'var(--tf-text-secondary)' }
  }
}

function reset(): void {
  registerForm.value = {
    password: '',
    confirmPassword: '',
    captchaId: '',
    mobile: '',
    captchaVerification: ''
  }
  captchaVerify.value = ''
  checkBox.value = false
}

const verify = ref<{ show: () => void } | null>(null)
const captchaType = ref<string>('')

function onShow(type: string): void {
  captchaType.value = type
  verify.value?.show()
}

const captchaVerify = ref<string>('')

/**
 * 验证票据由 Verify 组件直接 emit（不再走 $parent / update:value 协议）
 * 拿到票据后立即走与「弹窗关闭」相同的提交分支。
 */
function handleCaptchaSuccess(verification: string): void {
  if (!verification) return
  captchaVerify.value = verification
  void handleValueFromChild(CAPTCHA_PASSED)
}

/**
 * 验证码组件通过 `update:value` 传回 '关闭' 表示「弹窗已关闭且验证通过」
 *
 * 用中文字面量当协议值很脆，但改动它要同步 Verifition 组件的三处 emit，
 * 这里先集中成一个常量，避免这个字面量在页面里散落。
 */
const CAPTCHA_PASSED = '关闭'

async function handleValueFromChild(value: string): Promise<void> {
  if (value !== CAPTCHA_PASSED || !captchaVerify.value) return

  registerForm.value.captchaVerification = captchaVerify.value
  loading.value = true
  try {
    // 上一枚 captchaId 已被验证流程消费，重新取一枚再注册
    const result = await prepareCaptcha()
    if (!result) return
    await submitRegister()
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '网络异常'))
  } finally {
    loading.value = false
  }
}
</script>

<style scoped lang="scss">
.region-code {
  font-size: var(--tf-text-sm);
  color: var(--tf-text-secondary);
  font-weight: var(--tf-weight-medium);
}

.terms-checkbox {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 16px 0 20px;
  font-size: var(--tf-text-sm);
  line-height: var(--tf-leading-snug);

  .terms-text {
    color: var(--tf-text-secondary);

    .link {
      color: var(--tf-primary-text);
      cursor: pointer;
      text-decoration: none;
      /* 书名号里的内容不能被拆到两行（390px 下《隐私政策》会被断成「《隐私」+「政策》」） */
      white-space: nowrap;

      &:hover {
        text-decoration: underline;
      }
    }
  }
}
</style>
