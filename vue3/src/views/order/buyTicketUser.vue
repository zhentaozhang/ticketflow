<template>
  <div class="buy-ticket-user-page">
    <div class="buy-card">
      <div class="buy-card__header">
        <h2 class="buy-card__title">添加观演人</h2>
        <span class="buy-card__tip">请填写观演人的真实身份信息</span>
      </div>
      <div class="buy-card__body">
        <el-form
          ref="formTicketRef"
          :model="form"
          :rules="rules"
          label-position="top"
          @submit.prevent
        >
          <el-form-item label="真实姓名" prop="relName">
            <el-input v-model.trim="form.relName" placeholder="请填写观演人姓名" maxlength="30" />
          </el-form-item>
          <el-form-item label="证件类型" prop="idType">
            <el-select v-model="form.idType" style="width: 100%;">
              <el-option
                v-for="item in idType"
                :key="item.value"
                :value="item.value"
                :label="item.name"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="证件号码" prop="idNumber">
            <el-input
              v-model.trim="form.idNumber"
              :placeholder="idNumberPlaceholder"
              :maxlength="codeEquals(form.idType, 1) ? 18 : 40"
            />
          </el-form-item>

          <div class="agreement-tip">
            <el-icon class="icon"><Warning /></el-icon>
            点击确定表示您已阅读并同意
            <router-link class="link" :to="{ name: 'HelpUserAgreement' }" target="_blank">《实名须知》</router-link>
          </div>

          <div class="actions">
            <el-button size="large" plain :disabled="saving" @click="cancel">取消</el-button>
            <el-button
              size="large"
              type="primary"
              class="submit-btn"
              :loading="saving"
              @click="submit"
            >
              确认添加
            </el-button>
          </div>
        </el-form>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
/**
 * 添加观演人（下单流程内联入口）
 *
 * 约定：
 * - 身份证必须校验格式，只判非空会让填 3 个字也能加进观演人列表；
 * - 「取消」不能用 `router.replace({ name: 'orderIndex' })` —— replace 会把
 *   当前页从历史里抹掉，用户点取消后按浏览器返回键会越过下单页直接回到
 *   详情页，等于被挤出下单流程；
 * - 提交过程必须有 loading，否则连点两次会产生两条观演人记录。
 */
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import type { FormInstance, FormRules } from 'element-plus/es/components/form/index'
import { saveTicketUser } from '@/api/buyTicketUser'
import { useAuth } from '@/composables/useAuth'
import { ID_TYPE } from '@/utils/constants'
import { ID_CARD_PATTERN } from '@/utils/validators'
import { toast } from '@/utils/toast'
import { Warning } from '@element-plus/icons-vue'
import { isSuccessResponse } from '@/utils/response'
import { codeEquals } from '@/utils/code'

interface TicketUserForm {
  relName: string
  idType: string
  idNumber: string
  userId: string
}

const router = useRouter()
const { userId } = useAuth()
const formTicketRef = ref<FormInstance>()
const saving = ref(false)

const form = ref<TicketUserForm>({
  relName: '',
  idType: '1',
  idNumber: '',
  userId: '',
})

const idType = ref(ID_TYPE)

const idNumberPlaceholder = computed<string>(() =>
  codeEquals(form.value.idType, 1) ? '请填写 18 位身份证号' : '请填写证件号码',
)

function validateIdNumber(
  _rule: unknown,
  value: string,
  callback: (err?: Error) => void,
): void {
  if (!value) {
    callback(new Error('请填写证件号码'))
    return
  }
  // 只有身份证能本地校验，护照/回乡证等格式由后端判断
  if (codeEquals(form.value.idType, 1) && !ID_CARD_PATTERN.test(value)) {
    callback(new Error('请输入正确的 18 位身份证号'))
    return
  }
  callback()
}

const rules: FormRules<TicketUserForm> = {
  relName: [
    { required: true, message: '请填写观演人姓名', trigger: 'blur' },
    { min: 2, max: 30, message: '姓名长度为 2-30 个字符', trigger: 'blur' },
  ],
  idType: [{ required: true, message: '请选择证件类型', trigger: 'change' }],
  idNumber: [{ required: true, validator: validateIdNumber, trigger: 'blur' }],
}

/** 取消只是退出添加动作，应回到来源页（下单页），历史由 back 保留 */
function cancel(): void {
  if (window.history.state?.back) {
    router.back()
    return
  }
  router.push({ name: 'orderIndex' })
}

async function submit(): Promise<void> {
  if (!formTicketRef.value || saving.value) return
  const valid = await formTicketRef.value.validate().catch(() => false)
  if (!valid) return

  saving.value = true
  try {
    form.value.userId = userId.value ?? ''
    const response = await saveTicketUser(form.value)
    if (isSuccessResponse(response)) {
      toast.success('添加成功')
      router.back()
    } else {
      toast.error(response?.message || '保存失败')
    }
  } catch {
    // 错误提示由请求层统一弹出
  } finally {
    saving.value = false
  }
}
</script>

<style scoped lang="scss">
/* 原 calc(100vh - 280px) 里的 280 是手估的 Header + Footer 高度，
   实际随内容变化，页面要么留白过多要么被 Footer 压住。高度交给布局。 */
.buy-ticket-user-page {
  background: var(--tf-bg);
  display: flex;
  justify-content: center;
  align-items: flex-start;
  padding: 40px 20px 60px;
}

.buy-card {
  width: min(480px, 100%);
  background: var(--tf-surface);
  border-radius: var(--tf-radius-lg);
  border: 1px solid var(--tf-border);
  box-shadow: var(--tf-shadow-md);
  overflow: hidden;
}

.buy-card__header {
  padding: 24px 28px 18px;
  border-bottom: 1px solid var(--tf-border);
}

.buy-card__title {
  margin: 0 0 6px;
  font-size: 19px;
  font-weight: 700;
  color: var(--tf-text-primary);
}

.buy-card__tip {
  font-size: 12px;
  color: var(--tf-text-secondary);
}

.buy-card__body {
  padding: 24px 28px 28px;
}

.agreement-tip {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--tf-text-secondary);
  margin: 4px 0 20px;

  .icon {
    color: var(--tf-warning);
  }

  .link {
    color: var(--tf-primary);
    text-decoration: none;

    &:hover {
      text-decoration: underline;
    }
  }
}

.actions {
  display: flex;
  gap: 12px;

  :deep(.el-button) {
    flex: 1;
  }

  :deep(.el-button + .el-button) {
    margin-left: 0;
  }
}

@media (max-width: 767px) {
  .buy-ticket-user-page {
    padding: 24px 16px 40px;
  }

  .buy-card__header {
    padding: 20px 20px 16px;
  }

  .buy-card__body {
    padding: 20px;
  }
}
</style>
