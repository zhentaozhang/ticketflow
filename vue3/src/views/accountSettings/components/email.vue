<template>
  <PageCard title="邮箱验证" description="绑定邮箱后可用于找回密码、接收订单与演出通知">
      <el-form
        ref="editEmailRef"
        :model="editEmailForm"
        :rules="editEmailRules"
        class="edit-form"
        label-position="top"
      >
        <el-form-item label="邮箱地址" prop="email">
          <el-input
            v-model.trim="editEmailForm.email"
            type="email"
            placeholder="请输入邮箱地址"
            autocomplete="email"
            @keyup.enter="saveEmail"
          />
        </el-form-item>

        <div class="edit-form__actions">
          <el-button @click="router.back()">返回</el-button>
          <el-button type="primary" :loading="saving" @click.prevent="saveEmail">
            保存
          </el-button>
        </div>
      </el-form>
  </PageCard>
</template>

<script setup lang="ts">
/**
 * 邮箱验证
 *
 * 约定：
 * - 外层结构由 AccountLayout 提供，不要自带 Header + Footer（否则没有侧边栏）；
 * - 邮箱是登录凭据之一，换绑成功后后端会注销会话；前端必须同步 logOut 并跳登录，
 *   否则回到总览会立刻弹「登录状态已过期」；
 * - 校验规则的 trigger 不要带 `focus`：focus 时校验会让刚点进输入框
 *   就飘出「请输入正确的邮箱」。
 * 外层结构由 AccountLayout 提供。
 */
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import type { FormInstance, FormRules } from 'element-plus/es/components/form/index'
import { useAuthStore } from '@/store/modules/auth'
import { getEditEmailApi } from '@/api/accountSettings'
import { ElMessage } from 'element-plus/es/components/message/index'
import { EMAIL_PATTERN } from '@/utils/validators'
import { isSuccessResponse } from '@/utils/response'
import PageCard from '@/components/page-card/index.vue'

interface EditEmailForm {
  email: string
}

const router = useRouter()
const userStore = useAuthStore()
const editEmailRef = ref<FormInstance>()
const saving = ref(false)

// 后端 update/email 会用网关身份覆盖请求体 id，
// 前端无需（也不应该）自己声明操作的是哪个用户
const editEmailForm = ref<EditEmailForm>({ email: '' })

const editEmailRules: FormRules<EditEmailForm> = {
  email: [
    { required: true, message: '请输入邮箱地址', trigger: 'blur' },
    { pattern: EMAIL_PATTERN, message: '请输入正确的邮箱地址', trigger: 'blur' },
  ],
}

async function saveEmail(): Promise<void> {
  if (!editEmailRef.value) return
  const valid = await editEmailRef.value.validate().catch(() => false)
  if (!valid) return

  saving.value = true
  try {
    const response = await getEditEmailApi(editEmailForm.value)
    if (isSuccessResponse(response)) {
      ElMessage.success('邮箱已更换，请使用新邮箱重新登录')
      // 后端换绑成功后会注销会话，前端必须同步清掉登录态，否则回总览会立刻弹「登录已过期」
      await userStore.logOut()
      router.replace({ name: 'Login' })
    } else {
      ElMessage.error(response?.message || '保存失败，请稍后重试')
    }
  } catch {
    // 错误提示由请求层统一弹出
  } finally {
    saving.value = false
  }
}
</script>

