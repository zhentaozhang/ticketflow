<template>
  <PageCard title="手机号验证" description="手机号是登录账号之一，更换后需要重新登录">
      <el-form
        ref="editMobileRef"
        :model="editMobileForm"
        :rules="editMobileRules"
        class="edit-form"
        label-position="top"
      >
        <el-form-item label="手机号码" prop="mobile">
          <el-input
            v-model.trim="editMobileForm.mobile"
            type="tel"
            maxlength="11"
            placeholder="请输入 11 位手机号码"
            autocomplete="tel"
            @keyup.enter="saveMobile"
          />
        </el-form-item>

        <div class="edit-form__actions">
          <el-button @click="router.back()">返回</el-button>
          <el-button type="primary" :loading="saving" @click.prevent="saveMobile">
            保存
          </el-button>
        </div>
      </el-form>
  </PageCard>
</template>

<script setup lang="ts">
/**
 * 手机号验证
 *
 * 约定：
 * - 外层结构由 AccountLayout 提供，不要自带 Header + Footer（否则没有侧边栏）；
 * - 自定义校验函数的参数要标类型，不要隐式 any，也不要 `return callback(...)`
 *   （与 FormRules 期望的 void 返回不符）；
 * - 输入框必须有 maxlength，否则可以贴任意长度文本；
 * - 成功后会 logOut 并跳登录（手机号是登录凭据，换完必须重新认证），
 *   跳转用绝对路径，不要 `location.href = '../../login'` 这种相对路径整页刷新。
 * 外层结构由 AccountLayout 提供。
 */
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import type { FormInstance, FormRules } from 'element-plus/es/components/form/index'
import { useAuthStore } from '@/store/modules/auth'
import { getEditMobileApi } from '@/api/accountSettings'
import { ElMessage } from 'element-plus/es/components/message/index'
import { isPhoneNumber } from '@/utils/validators'
import { isSuccessResponse } from '@/utils/response'
import PageCard from '@/components/page-card/index.vue'

interface EditMobileForm {
  mobile: string
}

const router = useRouter()
const userStore = useAuthStore()
const editMobileRef = ref<FormInstance>()
const saving = ref(false)

// 后端 update/mobile 会用网关身份覆盖请求体 id，
// 前端无需（也不应该）自己声明操作的是哪个用户
const editMobileForm = ref<EditMobileForm>({ mobile: '' })

function validatePhone(
  _rule: unknown,
  value: string,
  callback: (err?: Error) => void,
): void {
  if (!value) {
    callback(new Error('请输入手机号码'))
    return
  }
  if (!isPhoneNumber(value)) {
    callback(new Error('请输入正确的 11 位手机号码'))
    return
  }
  callback()
}

const editMobileRules: FormRules<EditMobileForm> = {
  mobile: [{ required: true, validator: validatePhone, trigger: 'blur' }],
}

async function saveMobile(): Promise<void> {
  if (!editMobileRef.value) return
  const valid = await editMobileRef.value.validate().catch(() => false)
  if (!valid) return

  saving.value = true
  try {
    const response = await getEditMobileApi(editMobileForm.value)
    if (isSuccessResponse(response)) {
      ElMessage.success('手机号已更换，请使用新手机号重新登录')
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

