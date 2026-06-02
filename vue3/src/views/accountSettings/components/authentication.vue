<template>
  <PageCard title="实名认证" description="实名信息用于购票与入场核验，提交后不可随意修改">
      <el-form
        ref="authRef"
        :model="authForm"
        :rules="authRules"
        class="edit-form"
        label-position="top"
      >
        <el-form-item label="真实姓名" prop="relName">
          <el-input v-model.trim="authForm.relName" placeholder="请输入证件上的姓名" maxlength="30" />
        </el-form-item>
        <el-form-item label="身份证号码" prop="idNumber">
          <el-input
            v-model.trim="authForm.idNumber"
            placeholder="请输入 18 位身份证号"
            maxlength="18"
          />
        </el-form-item>

        <div class="edit-form__actions">
          <el-button @click="router.back()">返回</el-button>
          <el-button type="primary" :loading="saving" @click.prevent="saveAuth">
            提交认证
          </el-button>
        </div>
      </el-form>
  </PageCard>
</template>

<script setup lang="ts">
/**
 * 实名认证
 *
 * 约定：
 * - 身份证必须校验格式，只判非空会让随手填 3 个字的提交通过；
 * - 布局用 `.edit-card` 卡片风格，不要另用 `<el-row>` + 绝对居中
 *   （`.el-row{width:400px;height:400px;margin:100px auto 30px}` 这类写法），
 *   否则切换页面时会看到表单从居中跳到左上；
 * - 不要写任何样式表里不存在的类名（如 `input-with-select`）；
 * - 成功后 logOut 并跳登录，跳转用绝对路径而不是相对路径整页刷新。
 * 外层结构由 AccountLayout 提供。
 */
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import type { FormInstance, FormRules } from 'element-plus/es/components/form/index'
import { useAuth } from '@/composables/useAuth'
import { useAuthStore } from '@/store/modules/auth'
import { getAuthenticationApi } from '@/api/accountSettings'
import { ElMessage } from 'element-plus/es/components/message/index'
import { ID_CARD_PATTERN } from '@/utils/validators'
import { isSuccessResponse } from '@/utils/response'
import PageCard from '@/components/page-card/index.vue'

interface AuthForm {
  relName: string
  idNumber: string
  /**
   * 后端 UserAuthenticationDto.id 标了 @NotNull，
   * 且 UserController.authentication 是少数不覆盖请求体 id 的接口，
   * 因此这里仍需带上 id。
   */
  id: string
}

const router = useRouter()
const { userId } = useAuth()
const userStore = useAuthStore()
const authRef = ref<FormInstance>()
const saving = ref(false)

const authForm = ref<AuthForm>({
  relName: '',
  idNumber: '',
  id: userId.value ?? '',
})

function validateIdCard(
  _rule: unknown,
  value: string,
  callback: (err?: Error) => void,
): void {
  if (!value) {
    callback(new Error('请输入身份证号码'))
    return
  }
  if (!ID_CARD_PATTERN.test(value)) {
    callback(new Error('请输入正确的 18 位身份证号'))
    return
  }
  callback()
}

const authRules: FormRules<AuthForm> = {
  relName: [
    { required: true, message: '请输入真实姓名', trigger: 'blur' },
    { min: 2, max: 30, message: '姓名长度为 2-30 个字符', trigger: 'blur' },
  ],
  idNumber: [{ required: true, validator: validateIdCard, trigger: 'blur' }],
}

async function saveAuth(): Promise<void> {
  if (!authRef.value) return
  const valid = await authRef.value.validate().catch(() => false)
  if (!valid) return

  saving.value = true
  try {
    const response = await getAuthenticationApi(authForm.value)
    if (isSuccessResponse(response)) {
      ElMessage.success('实名认证已提交，请重新登录')
      // 实名信息影响下单资格，登录态中缓存的用户资料需要刷新
      await userStore.logOut()
      router.replace({ name: 'Login' })
    } else {
      ElMessage.error(response?.message || '提交失败，请稍后重试')
    }
  } catch {
    // 错误提示由请求层统一弹出
  } finally {
    saving.value = false
  }
}
</script>

