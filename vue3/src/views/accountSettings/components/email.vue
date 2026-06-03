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
 * - 保存成功后要刷新账号设置页的状态并回退，不要只弹一句「保存成功」——
 *   用户会停在一个已经保存完的表单上，看不出下一步该做什么；
 * - 校验规则的 trigger 不要带 `focus`：focus 时校验会让刚点进输入框
 *   就飘出「请输入正确的邮箱」。
 * 外层结构由 AccountLayout 提供。
 */
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import type { FormInstance, FormRules } from 'element-plus/es/components/form/index'
import { getEditEmailApi } from '@/api/accountSettings'
import { ElMessage } from 'element-plus/es/components/message/index'
import { EMAIL_PATTERN } from '@/utils/validators'
import { isSuccessResponse } from '@/utils/response'
import PageCard from '@/components/page-card/index.vue'

interface EditEmailForm {
  email: string
}

const router = useRouter()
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
      ElMessage.success('邮箱已保存')
      // 回到账号设置总览：那里会重新拉取 emailStatus 并更新未验证/已验证状态
      router.push({ name: 'AccountSettings' })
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

