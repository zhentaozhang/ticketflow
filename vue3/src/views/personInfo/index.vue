<template>
  <div>
    <!-- 用户信息卡片 -->
    <div class="user-hero-card">
      <div class="user-hero-avatar">
        <img src="@/assets/login/photo.png" alt="" width="60" height="60" />
      </div>
      <div class="user-hero-info">
        <h2 class="user-hero-name">{{ perInfoForm.name || '未设置昵称' }}</h2>
        <p class="user-hero-sub">完善实名与个人资料，购票与电子票入场更便捷</p>
      </div>
    </div>

    <PageCard title="个人信息">
      <template #description>完善更多个人信息，有助于我们为您提供更加个性化的服务</template>

        <!-- 加载态与表单分开：表单直接用空串初始化时，
             接口未返回用户就能开始打字，随后被回填的数据覆盖掉 -->
        <el-skeleton v-if="loading" :rows="5" animated />

        <el-form
          v-else
          ref="perInfoRef"
          :model="perInfoForm"
          :rules="perInfoRules"
          label-width="96px"
          class="perInfo-form"
        >
          <el-form-item label="昵称" prop="name">
            <el-input v-model="perInfoForm.name" placeholder="请输入昵称" maxlength="20" />
          </el-form-item>
          <el-form-item label="真实姓名">
            <el-input :model-value="realName || '未实名认证'" disabled />
          </el-form-item>
          <el-form-item label="性别" prop="gender">
            <el-radio-group v-model="perInfoForm.gender">
              <el-radio value="1">男</el-radio>
              <el-radio value="2">女</el-radio>
            </el-radio-group>
          </el-form-item>
          <el-form-item label="身份证号">
            <el-input :model-value="idNumber || '未实名认证'" disabled />
          </el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="saving" @click.prevent="savePersonInfo">
              保存信息
            </el-button>
            <router-link v-if="!IS_EXPERIENCE_ACCOUNT || authenticated" to="/accountSettings/authentication">
              <el-button>
                {{ authenticated ? '查看实名认证' : '去实名认证' }}
              </el-button>
            </router-link>
          </el-form-item>
        </el-form>
    </PageCard>
  </div>
</template>

<script setup lang="ts">
/**
 * 个人信息
 *
 * 外层结构由 AccountLayout 统一提供，本页不要再自带 Header + .red-line +
 * .section + MenuSideBar，侧栏高亮由路由推导、不要写死 activeIndex="3"。
 *
 * 三处容易写错的地方：
 * 1. `proxy.$refs.perInfoRef.validate` 用 `(proxy as any)` 绕过类型，且
 *    el-form 没有 ref 类型，任何 prop 名改动都要到运行时才发现；
 * 2. 真实姓名/身份证号是实名认证结果，不能从普通资料接口修改（后端 UserUpdateDto
 *    不接收这两个字段），这里只做只读展示并引导到 /accountSettings/authentication；
 * 3. 性别用了 `<el-radio value="1">`，只写 value 不写 label，
 *    在 Element Plus 2.9 下等价于没有文本的选项。
 */
import { ref, reactive, onMounted } from 'vue'
import type { FormInstance, FormRules } from 'element-plus/es/components/form/index'
import { getPersonInfoId, updatePersonInfo } from '@/api/personInfo'
import { toast } from '@/utils/toast'
import { useAuth } from '@/composables/useAuth'
import { useAuthStore } from '@/store/modules/auth'
import { isSuccessResponse } from '@/utils/response'
import { IS_EXPERIENCE_ACCOUNT } from '@/config/flags'
import PageCard from '@/components/page-card/index.vue'

interface PersonInfoForm {
  name: string
  gender: string
}

const { userId } = useAuth()
const authStore = useAuthStore()
const perInfoRef = ref<FormInstance>()
const loading = ref(false)
const saving = ref(false)
/** 实名信息只读展示（身份证号后端已脱敏） */
const realName = ref('')
const idNumber = ref('')
const authenticated = ref(false)

const perInfoForm = reactive<PersonInfoForm>({
  name: '',
  gender: '1',
})

const perInfoRules: FormRules<PersonInfoForm> = {
  name: [
    { required: true, message: '请输入昵称', trigger: 'blur' },
    { min: 2, max: 20, message: '昵称长度为 2-20 个字符', trigger: 'blur' },
  ],
  gender: [{ required: true, message: '请选择性别', trigger: 'change' }],
}

async function fetchPersonInfo(): Promise<void> {
  loading.value = true
  try {
    const response = await getPersonInfoId({ id: userId.value ?? '' })
    const {
      gender,
      idNumber: maskedIdNumber,
      name,
      relName,
      relAuthenticationStatus,
    } = response?.data ?? {}
    perInfoForm.name = name ?? ''
    perInfoForm.gender = gender === undefined || gender === null ? '1' : String(gender)
    realName.value = relName ?? ''
    idNumber.value = maskedIdNumber ?? ''
    authenticated.value = Number(relAuthenticationStatus) === 1
  } catch {
    // 拉取失败时保留空表单，用户可以手动填写后保存
  } finally {
    loading.value = false
  }
}

async function savePersonInfo(): Promise<void> {
  if (!perInfoRef.value) return
  const valid = await perInfoRef.value.validate().catch(() => false)
  if (!valid) return

  saving.value = true
  try {
    // 只提交后端 UserUpdateDto 允许的普通资料；真实姓名/身份证号走实名认证接口
    const response = await updatePersonInfo({
      name: perInfoForm.name,
      gender: Number(perInfoForm.gender),
    })
    if (isSuccessResponse(response)) {
      authStore.name = perInfoForm.name
      toast.success('保存成功')
    }
  } catch {
    // 错误提示由请求层统一弹出
  } finally {
    saving.value = false
  }
}

onMounted(() => {
  void fetchPersonInfo()
})
</script>

<style scoped lang="scss">
.user-hero-card {
  display: flex;
  align-items: center;
  gap: 20px;
  padding: 20px 24px;
  background: var(--tf-surface);
  border: 1px solid var(--tf-border);
  border-radius: var(--tf-radius-lg);
  margin-bottom: 20px;
  flex-wrap: wrap;

  .user-hero-avatar img {
    width: 56px;
    height: 56px;
    border-radius: var(--tf-radius-full);
    border: 1px solid var(--tf-border);
    display: block;
    object-fit: cover;
  }

  .user-hero-info {
    flex: 1;
    min-width: 0;

    .user-hero-name {
      margin: 0 0 4px;
      font-size: var(--tf-text-xl);
      font-weight: var(--tf-weight-bold);
      color: var(--tf-text-primary);
    }

    .user-hero-sub {
      margin: 0;
      font-size: var(--tf-text-sm);
      color: var(--tf-text-secondary);
    }
  }
}

.perInfo-form {
  max-width: 480px;
  margin-top: 8px;
}

@media (max-width: 767px) {
  .perInfo-form {
    /* 窄屏下 label 与输入框并排会把输入框压到无法使用 */
    :deep(.el-form-item__label) {
      width: auto !important;
      float: none;
      justify-content: flex-start;
    }

    :deep(.el-form-item__content) {
      margin-left: 0 !important;
    }
  }
}
</style>
