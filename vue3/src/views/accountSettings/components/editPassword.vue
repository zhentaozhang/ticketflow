<template>
  <PageCard title="修改登录密码" description="修改成功后需要使用新密码重新登录">
      <el-form
        ref="editPsdRef"
        :model="editPsdForm"
        :rules="editPsdRules"
        class="edit-form"
        label-position="top"
      >
        <el-form-item label="原密码" prop="oldPassword">
          <el-input
            v-model="editPsdForm.oldPassword"
            type="password"
            show-password
            placeholder="请输入当前登录密码"
            autocomplete="current-password"
          />
        </el-form-item>
        <el-form-item label="新密码" prop="password">
          <el-input
            v-model="editPsdForm.password"
            type="password"
            show-password
            placeholder="6-20 位，需包含字母、数字、符号中至少两类"
            autocomplete="new-password"
          />
        </el-form-item>
        <el-form-item label="确认新密码" prop="confirmPassword">
          <el-input
            v-model="editPsdForm.confirmPassword"
            type="password"
            show-password
            placeholder="请再次输入新密码"
            autocomplete="new-password"
          />
        </el-form-item>

        <div class="edit-form__actions">
          <el-button @click="router.back()">返回</el-button>
          <el-button type="primary" :loading="saving" @click.prevent="savePsd">
            保存修改
          </el-button>
        </div>
      </el-form>
  </PageCard>
</template>

<script setup lang="ts">
/**
 * 修改登录密码
 *
 * 约定：
 * - 外层结构由 AccountLayout 提供，不要自带 Header + Footer（否则没有侧边栏）；
 * - 垂直居中不要用 `min-height: calc(100vh - 300px)` 这类猜测值，
 *   与实际剩余高度不符，页面不是居中偏上就是溢出；
 * - 必须有「确认新密码」字段，只有「原密码 + 新密码」时输错一个就直接改掉账号密码；
 * - 表单实例用类型化的 ref 取，不要用无类型的 `proxy.$refs`，
 *   字段改名要到运行时才会发现。
 * 样式与另外三个子页统一。
 */
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import type { FormInstance, FormRules } from 'element-plus/es/components/form/index'
import { getEditPsdApi } from '@/api/accountSettings'
import { ElMessage } from 'element-plus/es/components/message/index'
import { useAuthStore } from '@/store/modules/auth'
import { isStrongPassword, PASSWORD_RULE_MESSAGE } from '@/utils/validators'
import { isSuccessResponse } from '@/utils/response'
import PageCard from '@/components/page-card/index.vue'

interface EditPsdForm {
  oldPassword: string
  password: string
  confirmPassword: string
}

const router = useRouter()
const userStore = useAuthStore()
const editPsdRef = ref<FormInstance>()
const saving = ref(false)

// 身份由网关按登录态注入，前端不传 id；改密必须带上原密码做二次校验
const editPsdForm = ref<EditPsdForm>({
  oldPassword: '',
  password: '',
  confirmPassword: '',
})

function validateNewPassword(
  _rule: unknown,
  value: string,
  callback: (err?: Error) => void,
): void {
  if (!value) {
    callback(new Error('请输入新密码'))
    return
  }
  if (value === editPsdForm.value.oldPassword) {
    callback(new Error('新密码不能与原密码相同'))
    return
  }
  if (!isStrongPassword(value)) {
    callback(new Error(PASSWORD_RULE_MESSAGE))
    return
  }
  callback()
}

function validateConfirmPassword(
  _rule: unknown,
  value: string,
  callback: (err?: Error) => void,
): void {
  if (!value) {
    callback(new Error('请再次输入新密码'))
    return
  }
  if (value !== editPsdForm.value.password) {
    callback(new Error('两次输入的新密码不一致'))
    return
  }
  callback()
}

const editPsdRules: FormRules<EditPsdForm> = {
  oldPassword: [{ required: true, message: '请输入当前登录密码', trigger: 'blur' }],
  password: [{ validator: validateNewPassword, trigger: ['blur', 'change'] }],
  confirmPassword: [{ validator: validateConfirmPassword, trigger: ['blur', 'change'] }],
}

async function savePsd(): Promise<void> {
  if (!editPsdRef.value) return
  const valid = await editPsdRef.value.validate().catch(() => false)
  if (!valid) return

  saving.value = true
  try {
    const response = await getEditPsdApi({
      oldPassword: editPsdForm.value.oldPassword,
      password: editPsdForm.value.password,
    })

    if (isSuccessResponse(response)) {
      ElMessage.success('密码已修改，请使用新密码重新登录')
      // 改密后旧 token 仍然有效，但必须让用户重新认证：
      // 用 router.replace 而不是 location.href，避免整页刷新丢掉提示与跳转
      await userStore.logOut()
      router.replace({ name: 'Login' })
    } else {
      ElMessage.error(response?.message || '修改失败，请检查原密码')
    }
  } catch {
    // 错误提示由请求层统一弹出
  } finally {
    saving.value = false
  }
}
</script>

